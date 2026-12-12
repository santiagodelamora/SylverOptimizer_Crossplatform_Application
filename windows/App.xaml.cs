using System;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Threading;
using SylverOptimizer.Services;

namespace SylverOptimizer;

/// <summary>
/// Interaction logic for App.xaml
/// </summary>
public partial class App : Application
{
    private readonly SingleInstanceGuard _singleInstance = new();

    protected override void OnStartup(StartupEventArgs e)
    {
        // Sin estos manejadores, una excepción en un handler async void cerraba la app sin aviso
        DispatcherUnhandledException += OnDispatcherUnhandledException;
        TaskScheduler.UnobservedTaskException += OnUnobservedTaskException;
        AppDomain.CurrentDomain.UnhandledException += OnUnhandledException;

        base.OnStartup(e);

        bool isElevatedRelaunch = Array.IndexOf(e.Args, SingleInstanceGuard.ElevatedRelaunchArgument) >= 0;
        if (!_singleInstance.TryAcquire(isElevatedRelaunch))
        {
            if (!SingleInstanceGuard.SignalExistingInstance())
            {
                MessageBox.Show(
                    "SylverOptimizer ya está abierto como Administrador. Usa la ventana que ya está abierta.",
                    "SylverOptimizer",
                    MessageBoxButton.OK,
                    MessageBoxImage.Information);
            }

            Shutdown(0);
            return;
        }

        _singleInstance.ListenForActivation(() => Dispatcher.BeginInvoke(ActivateMainWindow));

        // La ventana se crea aquí (no con StartupUri) para no abrirla cuando ya hay otra instancia
        var window = new MainWindow();
        MainWindow = window;
        window.Show();
    }

    protected override void OnExit(ExitEventArgs e)
    {
        _singleInstance.Dispose();
        base.OnExit(e);
    }

    /// <summary>Trae al frente la ventana cuando otra instancia lo pide.</summary>
    private void ActivateMainWindow()
    {
        if (MainWindow is not { } window)
        {
            return;
        }

        if (window.WindowState == WindowState.Minimized)
        {
            window.WindowState = WindowState.Normal;
        }

        window.Show();
        window.Activate();

        // Windows no siempre deja pasar Activate desde otro proceso: alternar Topmost la trae al frente
        window.Topmost = true;
        window.Topmost = false;
    }

    /// <summary>
    /// Excepciones en el hilo de la interfaz, incluidas las de los handlers async void. Se muestran en la
    /// ventana y la app sigue abierta; si la ventana todavía no existe, se avisa y se cierra.
    /// </summary>
    private void OnDispatcherUnhandledException(object sender, DispatcherUnhandledExceptionEventArgs e)
    {
        ErrorLog.Write("Excepción no controlada en la interfaz", e.Exception);
        e.Handled = true;

        if (MainWindow is MainWindow { IsLoaded: true } window)
        {
            window.ReportUnexpectedError(e.Exception);
            return;
        }

        // Falló el arranque de la ventana: seguir abierta dejaría la app corriendo sin interfaz
        MessageBox.Show(
            $"SylverOptimizer no pudo iniciarse: {e.Exception.Message}\n\nDetalles en {ErrorLog.FilePath}",
            "SylverOptimizer",
            MessageBoxButton.OK,
            MessageBoxImage.Error);
        Shutdown(1);
    }

    /// <summary>Excepciones de tareas que nadie esperó; llegan desde el hilo del finalizador.</summary>
    private void OnUnobservedTaskException(object? sender, UnobservedTaskExceptionEventArgs e)
    {
        ErrorLog.Write("Excepción no observada en una tarea", e.Exception);
        e.SetObserved();

        Dispatcher.BeginInvoke(() =>
        {
            if (MainWindow is MainWindow { IsLoaded: true } window)
            {
                window.ReportUnexpectedError(e.Exception.GetBaseException());
            }
        });
    }

    /// <summary>
    /// Excepciones en otros hilos: el proceso se cierra igual, pero queda el registro en disco.
    /// </summary>
    private static void OnUnhandledException(object sender, UnhandledExceptionEventArgs e)
    {
        if (e.ExceptionObject is Exception exception)
        {
            ErrorLog.Write("Excepción no controlada en un hilo secundario", exception);
        }
    }
}
