using System;
using System.Threading;

namespace SylverOptimizer.Services;

/// <summary>
/// Garantiza una sola instancia de la app por sesión de Windows: dos ventanas abiertas serían dos
/// auto-optimizadores recortando la RAM a la vez. La segunda instancia pide a la primera que traiga su
/// ventana al frente y se cierra.
/// </summary>
internal sealed class SingleInstanceGuard : IDisposable
{
    /// <summary>
    /// Argumento con el que la app se reinicia como Administrador. La instancia anterior todavía tiene el
    /// mutex mientras se cierra, así que la nueva espera a recibirlo en vez de salir.
    /// </summary>
    public const string ElevatedRelaunchArgument = "--elevated-relaunch";

    private const string MutexName = @"Local\SylverOptimizer.SingleInstance";
    private const string ActivateEventName = @"Local\SylverOptimizer.Activate";
    private static readonly TimeSpan RelaunchWait = TimeSpan.FromSeconds(10);

    private Mutex? _mutex;
    private bool _ownsMutex;
    private EventWaitHandle? _activateEvent;
    private RegisteredWaitHandle? _activateWait;

    /// <summary>
    /// Intenta ser la instancia principal. Devuelve false si ya hay otra abierta.
    /// </summary>
    public bool TryAcquire(bool isElevatedRelaunch)
    {
        try
        {
            _mutex = new Mutex(initiallyOwned: false, MutexName);
            try
            {
                _ownsMutex = _mutex.WaitOne(isElevatedRelaunch ? RelaunchWait : TimeSpan.Zero);
            }
            catch (AbandonedMutexException)
            {
                // La instancia anterior se cerró sin liberarlo: el mutex queda para esta
                _ownsMutex = true;
            }

            // Si el reinicio como Administrador no lo recibe a tiempo sigue igual: perder la ventana elevada sería peor
            return _ownsMutex || isElevatedRelaunch;
        }
        catch (UnauthorizedAccessException)
        {
            // La instancia abierta corre como Administrador y esta no tiene permiso para abrir su mutex
            return false;
        }
    }

    /// <summary>
    /// Escucha los pedidos de otras instancias para traer la ventana al frente. <paramref name="onActivate"/>
    /// se llama desde un hilo del pool.
    /// </summary>
    public void ListenForActivation(Action onActivate)
    {
        try
        {
            _activateEvent = new EventWaitHandle(false, EventResetMode.AutoReset, ActivateEventName);
            _activateWait = ThreadPool.RegisterWaitForSingleObject(
                _activateEvent,
                (_, _) => onActivate(),
                null,
                Timeout.Infinite,
                executeOnlyOnce: false);
        }
        catch
        {
            // Sin activación remota la app funciona igual; solo no se trae al frente desde otra instancia
        }
    }

    /// <summary>
    /// Pide a la instancia principal que traiga su ventana al frente. Devuelve false si no se pudo, por
    /// ejemplo porque la principal corre como Administrador.
    /// </summary>
    public static bool SignalExistingInstance()
    {
        try
        {
            if (EventWaitHandle.TryOpenExisting(ActivateEventName, out var activateEvent))
            {
                using (activateEvent)
                {
                    return activateEvent.Set();
                }
            }
        }
        catch
        {
            // Sin permiso para abrir el evento de la instancia elevada
        }

        return false;
    }

    public void Dispose()
    {
        _activateWait?.Unregister(null);
        _activateEvent?.Dispose();

        if (_ownsMutex)
        {
            try
            {
                _mutex?.ReleaseMutex();
            }
            catch (ApplicationException)
            {
                // Solo puede liberarlo el hilo que lo tomó; al cerrar el proceso Windows lo libera igual
            }
        }

        _mutex?.Dispose();
    }
}
