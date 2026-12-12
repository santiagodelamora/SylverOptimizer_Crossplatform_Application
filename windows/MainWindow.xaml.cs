using System;
using System.Collections.Generic;
using System.ComponentModel;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Shapes;
using System.Windows.Threading;
using SylverOptimizer.Services;
using SylverOptimizer.ViewModels;

namespace SylverOptimizer;

/// <summary>
/// Ventana principal. Solo muestra el estado de <see cref="DashboardViewModel"/>, le pasa las acciones
/// del usuario y aplica los temas de color; la lógica vive en el ViewModel.
/// </summary>
public partial class MainWindow : Window
{
    private readonly DashboardViewModel _viewModel;
    private readonly AppSettingsService _settingsService;
    private readonly DispatcherTimer _telemetryTimer;

    private bool _isSyncingSettingsUi;

    private SolidColorBrush _currentAccentPrimaryBrush = new(Color.FromRgb(0x00, 0xE6, 0x76));
    private SolidColorBrush _currentAccentSecondaryBrush = new(Color.FromRgb(0x00, 0xB0, 0xFF));
    private static readonly SolidColorBrush BrushWarning = new(Color.FromRgb(0xFF, 0xB3, 0x00));
    private static readonly SolidColorBrush BrushCritical = new(Color.FromRgb(0xFF, 0x52, 0x52));

    public MainWindow()
    {
        InitializeComponent();
        EnsureWindowFitsWorkArea();
        SourceInitialized += (_, _) => EnsureWindowFitsWorkArea();

        _settingsService = new AppSettingsService();
        _viewModel = new DashboardViewModel(_settingsService, new SystemMonitorService(), new OptimizerService());
        _viewModel.PropertyChanged += ViewModel_PropertyChanged;

        ActivityLogListBox.ItemsSource = _viewModel.ActivityLog;

        _telemetryTimer = new DispatcherTimer
        {
            Interval = TimeSpan.FromMilliseconds(_settingsService.Current.TelemetryIntervalMs)
        };
        _telemetryTimer.Tick += TelemetryTimer_Tick;

        LoadAndApplySettingsToUi(saveTheme: false);
        ConfigureHeaderAndPrivilegeState();

        Loaded += MainWindow_Loaded;
    }

    private async void MainWindow_Loaded(object sender, RoutedEventArgs e)
    {
        await _viewModel.InitializeAsync();
        _telemetryTimer.Start();

        // Escaneo inicial rápido de caché en segundo plano
        await _viewModel.RefreshCacheSizeAsync();
    }

    private void ConfigureHeaderAndPrivilegeState()
    {
        CpuModelPopupText.Text = _viewModel.CpuModelName;
        CpuDetailsPopupText.Text = $"{_viewModel.LogicalCores} Núcleos Lógicos • Arquitectura x64";
        CpuInfoButton.ToolTip = $"Ver modelo de CPU: {_viewModel.CpuModelName}";
        CpuCoresShortText.Text = $"{_viewModel.LogicalCores} Núcleos Lógicos";

        if (_viewModel.IsRunningAsAdmin)
        {
            AdminElevateButton.Content = "⚡ Modo Administrador Activo";
            AdminElevateButton.IsEnabled = false;
            AdminElevateButton.Foreground = _currentAccentPrimaryBrush;
        }
        else
        {
            AdminElevateButton.Content = "🛡️ Elevar a Administrador (Standby List)";
            AdminElevateButton.ToolTip = "Reinicia la aplicación con permisos de Administrador para desbloquear el vaciado de la Standby List del kernel y la limpieza de C:\\Windows\\Temp.";
        }
    }

    private void CpuInfoButton_Click(object sender, RoutedEventArgs e)
    {
        CpuInfoPopup.IsOpen = true;
    }

    private void CloseCpuInfoPopup_MouseLeftButtonUp(object sender, MouseButtonEventArgs e)
    {
        CpuInfoPopup.IsOpen = false;
    }

    private void EnsureWindowFitsWorkArea()
    {
        if (WindowState != WindowState.Normal)
        {
            return;
        }

        Rect workArea = SystemParameters.WorkArea;

        if (Width > workArea.Width - 16)
        {
            Width = Math.Max(MinWidth, workArea.Width - 16);
        }

        if (Height > workArea.Height - 16)
        {
            Height = Math.Max(MinHeight, workArea.Height - 16);
        }

        if (!double.IsNaN(Top))
        {
            if (Top < workArea.Top)
            {
                Top = workArea.Top + 4;
            }
            else if (Top + Height > workArea.Bottom)
            {
                Top = Math.Max(workArea.Top, workArea.Bottom - Height);
            }
        }

        if (!double.IsNaN(Left))
        {
            if (Left < workArea.Left)
            {
                Left = workArea.Left + 4;
            }
            else if (Left + Width > workArea.Right)
            {
                Left = Math.Max(workArea.Left, workArea.Right - Width);
            }
        }
    }

    // =========================================================================
    // ESTADO DEL VIEWMODEL EN PANTALLA
    // =========================================================================

    private void ViewModel_PropertyChanged(object? sender, PropertyChangedEventArgs e)
    {
        switch (e.PropertyName)
        {
            case nameof(DashboardViewModel.Snapshot):
                RenderTelemetry();
                break;
            case nameof(DashboardViewModel.TopProcesses):
                TopProcessesListBox.ItemsSource = _viewModel.TopProcesses;
                break;
            case nameof(DashboardViewModel.SessionFreedRamMb):
                SessionRamFreedText.Text = DashboardViewModel.FormatSize(_viewModel.SessionFreedRamMb);
                break;
            case nameof(DashboardViewModel.SessionCleanedCacheMb):
                SessionCacheCleanedText.Text = DashboardViewModel.FormatSize(_viewModel.SessionCleanedCacheMb);
                break;
            case nameof(DashboardViewModel.DiskCacheSizeText):
                DiskCacheSizeText.Text = _viewModel.DiskCacheSizeText;
                break;
            case nameof(DashboardViewModel.LastActionBannerText):
                LastActionBannerText.Text = _viewModel.LastActionBannerText;
                break;
            case nameof(DashboardViewModel.IsBusy):
                SetButtonsEnabled(!_viewModel.IsBusy);
                break;
        }
    }

    private void SetButtonsEnabled(bool enabled)
    {
        OneClickOptimizeButton.IsEnabled = enabled;
        ReleaseRamButton.IsEnabled = enabled;
        PurgeStandbyButton.IsEnabled = enabled;
        ScanDiskCacheButton.IsEnabled = enabled;
        CleanDiskCacheButton.IsEnabled = enabled;
        RefreshProcessesButton.IsEnabled = enabled;

        // Incluye los botones "Liberar" de cada fila de la lista de procesos
        TopProcessesListBox.IsEnabled = enabled;
    }

    /// <summary>
    /// Muestra en el banner y el registro un error no controlado (lo llama App) sin cerrar la app.
    /// </summary>
    public void ReportUnexpectedError(Exception exception)
    {
        _viewModel.ReportUnexpectedError(exception.Message);
    }

    // =========================================================================
    // NAVEGACIÓN Y SISTEMA DE TEMAS / CONFIGURACIÓN
    // =========================================================================

    private void NavDashboardButton_Click(object sender, RoutedEventArgs e)
    {
        SwitchMainView(showSettings: false);
    }

    private void NavSettingsButton_Click(object sender, RoutedEventArgs e)
    {
        SwitchMainView(showSettings: true);
    }

    private void SwitchMainView(bool showSettings)
    {
        DashboardViewGrid.Visibility = showSettings ? Visibility.Collapsed : Visibility.Visible;
        SettingsViewScrollViewer.Visibility = showSettings ? Visibility.Visible : Visibility.Collapsed;

        var activeStyle = (Style)FindResource("CyanActionButton");
        var inactiveStyle = (Style)FindResource("SecondaryActionButton");

        NavDashboardButton.Style = showSettings ? inactiveStyle : activeStyle;
        NavSettingsButton.Style = showSettings ? activeStyle : inactiveStyle;
    }

    private void LoadAndApplySettingsToUi(bool saveTheme)
    {
        _isSyncingSettingsUi = true;
        try
        {
            var cfg = _settingsService.Current;

            ApplyColorTheme(cfg.ThemeId, saveChange: saveTheme);

            AutoOptimizeCheckBox.IsChecked = cfg.AutoOptimizeEnabled;
            SettingsAutoOptimizeCheckBox.IsChecked = cfg.AutoOptimizeEnabled;

            AutoThresholdSlider.Value = cfg.AutoOptimizeThresholdPercent;
            UpdateAutoThresholdLabels(cfg.AutoOptimizeThresholdPercent);

            FlushDnsOnCleanCheckBox.IsChecked = cfg.FlushDnsOnClean;
            PurgeStandbyOnOneClickCheckBox.IsChecked = cfg.PurgeStandbyOnOneClick;

            UpdateCleanDiskButtonLabel(cfg.FlushDnsOnClean);
            UpdateTelemetryIntervalButtons(cfg.TelemetryIntervalMs);

            if (_telemetryTimer != null)
            {
                _telemetryTimer.Interval = TimeSpan.FromMilliseconds(cfg.TelemetryIntervalMs);
            }
        }
        finally
        {
            _isSyncingSettingsUi = false;
        }
    }

    private void ApplyColorTheme(string themeId, bool saveChange)
    {
        var theme = _settingsService.GetThemeById(themeId);
        _settingsService.Current.ThemeId = theme.Id;

        _currentAccentPrimaryBrush = new SolidColorBrush(theme.AccentPrimary);
        _currentAccentSecondaryBrush = new SolidColorBrush(theme.AccentSecondary);

        Resources["WindowBgBrush"] = new SolidColorBrush(theme.WindowBg);
        Resources["CardBgBrush"] = new SolidColorBrush(theme.CardBg);
        Resources["CardBorderBrush"] = new SolidColorBrush(theme.CardBorder);
        Resources["SubCardBgBrush"] = new SolidColorBrush(theme.SubCardBg);
        Resources["SubCardBorderBrush"] = new SolidColorBrush(theme.SubCardBorder);
        Resources["LogBgBrush"] = new SolidColorBrush(theme.LogBg);
        Resources["TextPrimaryBrush"] = new SolidColorBrush(theme.TextPrimary);
        Resources["TextSecondaryBrush"] = new SolidColorBrush(theme.TextSecondary);
        Resources["TextMutedBrush"] = new SolidColorBrush(theme.TextMuted);

        Resources["AccentGreenBrush"] = _currentAccentPrimaryBrush;
        Resources["AccentPrimaryButtonBgBrush"] = new SolidColorBrush(theme.AccentPrimaryButtonBg);
        Resources["AccentPrimaryButtonFgBrush"] = new SolidColorBrush(theme.AccentPrimaryButtonFg);

        Resources["AccentCyanBrush"] = _currentAccentSecondaryBrush;
        Resources["AccentSecondaryBgBrush"] = new SolidColorBrush(theme.AccentSecondaryBg);
        Resources["AccentSecondaryBorderBrush"] = new SolidColorBrush(theme.AccentSecondaryBorder);
        Resources["AccentSecondaryFgBrush"] = new SolidColorBrush(theme.AccentSecondaryFg);

        Resources["AccentPurpleBrush"] = new SolidColorBrush(theme.AccentTertiary);

        Resources["SecondaryButtonBgBrush"] = new SolidColorBrush(theme.SecondaryButtonBg);
        Resources["SecondaryButtonHoverBgBrush"] = new SolidColorBrush(theme.SecondaryButtonHoverBg);
        Resources["SecondaryButtonBorderBrush"] = new SolidColorBrush(theme.SecondaryButtonBorder);

        Resources["BannerBorderBrush"] = new SolidColorBrush(theme.BannerBorder);
        Resources["RamChartAreaBrush"] = new SolidColorBrush(Color.FromArgb(0x2E, theme.AccentPrimary.R, theme.AccentPrimary.G, theme.AccentPrimary.B));
        Resources["CpuChartAreaBrush"] = new SolidColorBrush(Color.FromArgb(0x2E, theme.AccentSecondary.R, theme.AccentSecondary.G, theme.AccentSecondary.B));

        var logoGrad = new LinearGradientBrush
        {
            StartPoint = new Point(0, 0),
            EndPoint = new Point(1, 1)
        };
        logoGrad.GradientStops.Add(new GradientStop(theme.AccentPrimary, 0.0));
        logoGrad.GradientStops.Add(new GradientStop(theme.AccentSecondary, 1.0));
        Resources["LogoGradientBrush"] = logoGrad;

        var bannerGrad = new LinearGradientBrush
        {
            StartPoint = new Point(0, 0),
            EndPoint = new Point(1, 0)
        };
        bannerGrad.GradientStops.Add(new GradientStop(theme.BannerGradStart, 0.0));
        bannerGrad.GradientStops.Add(new GradientStop(theme.BannerGradMid, 0.55));
        bannerGrad.GradientStops.Add(new GradientStop(theme.BannerGradEnd, 1.0));
        Resources["BannerGradientBrush"] = bannerGrad;

        SelectedThemeSummaryText.Text = $"Tema activo: {theme.Name}";

        if (_viewModel.IsRunningAsAdmin)
        {
            AdminElevateButton.Foreground = _currentAccentPrimaryBrush;
        }

        RefreshThemeCards(theme.Id);

        // Repinta medidores y estado con los colores nuevos, sin tomar otra lectura
        RenderTelemetry();

        if (saveChange)
        {
            _settingsService.SaveSettings();
        }
    }

    private void RefreshThemeCards(string selectedId)
    {
        var cards = new List<ThemeCardItem>(_settingsService.Themes.Count);
        foreach (var theme in _settingsService.Themes)
        {
            bool isSelected = string.Equals(theme.Id, selectedId, StringComparison.OrdinalIgnoreCase);
            cards.Add(new ThemeCardItem(theme, isSelected));
        }

        ThemesItemsControl.ItemsSource = cards;
    }

    private void ThemeCard_MouseLeftButtonUp(object sender, MouseButtonEventArgs e)
    {
        if (sender is FrameworkElement { Tag: string themeId })
        {
            ApplyColorTheme(themeId, saveChange: true);
        }
    }

    private void SelectThemeButton_Click(object sender, RoutedEventArgs e)
    {
        if (sender is FrameworkElement { Tag: string themeId })
        {
            ApplyColorTheme(themeId, saveChange: true);
            e.Handled = true;
        }
    }

    private void AutoOptimizeCheckBox_Changed(object sender, RoutedEventArgs e)
    {
        OnAutoOptimizeToggled(AutoOptimizeCheckBox.IsChecked == true);
    }

    private void SettingsAutoOptimizeCheckBox_Changed(object sender, RoutedEventArgs e)
    {
        OnAutoOptimizeToggled(SettingsAutoOptimizeCheckBox.IsChecked == true);
    }

    /// <summary>Las dos casillas (panel y Configuración) muestran el mismo ajuste.</summary>
    private void OnAutoOptimizeToggled(bool enabled)
    {
        if (_isSyncingSettingsUi)
        {
            return;
        }

        _isSyncingSettingsUi = true;
        try
        {
            AutoOptimizeCheckBox.IsChecked = enabled;
            SettingsAutoOptimizeCheckBox.IsChecked = enabled;
            _viewModel.SetAutoOptimize(enabled);
        }
        finally
        {
            _isSyncingSettingsUi = false;
        }
    }

    private void AutoThresholdSlider_ValueChanged(object sender, RoutedPropertyChangedEventArgs<double> e)
    {
        if (!IsLoaded && _isSyncingSettingsUi)
        {
            return;
        }

        int threshold = (int)Math.Round(e.NewValue);
        UpdateAutoThresholdLabels(threshold);

        // Se dispara también en InitializeComponent, antes de crear el ViewModel
        if (!_isSyncingSettingsUi && _viewModel != null)
        {
            _viewModel.SetAutoOptimizeThreshold(threshold);
        }
    }

    private void UpdateAutoThresholdLabels(int threshold)
    {
        if (AutoThresholdValueText != null)
        {
            AutoThresholdValueText.Text = $"{threshold}%";
        }

        if (AutoOptimizeCheckBox != null)
        {
            AutoOptimizeCheckBox.Content = $"Auto-liberar RAM (>{threshold}%)";
        }
    }

    private void CleaningOptionsCheckBox_Changed(object sender, RoutedEventArgs e)
    {
        if (_isSyncingSettingsUi || _viewModel == null)
        {
            return;
        }

        bool flushDns = FlushDnsOnCleanCheckBox.IsChecked == true;
        bool purgeStandby = PurgeStandbyOnOneClickCheckBox.IsChecked == true;

        _viewModel.SetCleaningOptions(flushDns, purgeStandby);
        UpdateCleanDiskButtonLabel(flushDns);
    }

    private void UpdateCleanDiskButtonLabel(bool flushDns)
    {
        if (CleanDiskCacheButton != null)
        {
            CleanDiskCacheButton.Content = flushDns
                ? "🗑️ Limpiar Caché Temporal + DNS"
                : "🗑️ Limpiar Caché Temporal";
        }
    }

    private void TelemetryIntervalButton_Click(object sender, RoutedEventArgs e)
    {
        if (sender is Button { Tag: string tagStr } && int.TryParse(tagStr, out int intervalMs))
        {
            _viewModel.SetTelemetryInterval(intervalMs);
            _telemetryTimer.Interval = TimeSpan.FromMilliseconds(intervalMs);
            UpdateTelemetryIntervalButtons(intervalMs);
        }
    }

    private void UpdateTelemetryIntervalButtons(int intervalMs)
    {
        var activeStyle = (Style)FindResource("CyanActionButton");
        var inactiveStyle = (Style)FindResource("SecondaryActionButton");

        IntervalFastButton.Style = intervalMs == 500 ? activeStyle : inactiveStyle;
        IntervalNormalButton.Style = intervalMs == 1000 ? activeStyle : inactiveStyle;
        IntervalEcoButton.Style = intervalMs == 2000 ? activeStyle : inactiveStyle;
    }

    private void ResetSettingsButton_Click(object sender, RoutedEventArgs e)
    {
        _viewModel.ResetDefaults();
        LoadAndApplySettingsToUi(saveTheme: true);
    }

    // =========================================================================
    // TELEMETRÍA Y GRÁFICOS EN TIEMPO REAL
    // =========================================================================

    private async void TelemetryTimer_Tick(object? sender, EventArgs e)
    {
        await _viewModel.TickAsync();
    }

    /// <summary>Muestra la última lectura del ViewModel (no hace nada antes de la primera).</summary>
    private void RenderTelemetry()
    {
        if (_viewModel?.Snapshot is not { } snap)
        {
            return;
        }

        // Actualizar etiquetas de RAM
        RamTotalHeaderLabel.Text = $"{snap.TotalRamGb:N1} GB Totales";
        RamPercentText.Text = $"{snap.RamUsagePercent:N0}%";
        RamUsedShortText.Text = $"{snap.UsedRamGb:N1} / {snap.TotalRamGb:N1} GB";
        RamUsedDetailText.Text = $"{snap.UsedRamGb:N2} GB";
        RamAvailableDetailText.Text = $"{snap.AvailableRamGb:N2} GB";
        RamCacheDetailText.Text = $"{snap.SystemCacheGb:N2} GB";
        RamCommitDetailText.Text = $"{snap.CommitTotalGb:N1} / {snap.CommitLimitGb:N1} GB";

        // Actualizar etiquetas de CPU
        CpuPercentText.Text = $"{snap.CpuUsagePercent:N0}%";
        CpuProcessesText.Text = snap.ProcessCount.ToString("N0");
        CpuThreadsText.Text = snap.ThreadCount.ToString("N0");
        CpuHandlesText.Text = snap.HandleCount.ToString("N0");

        // Actualizar colores y medidores circulares según el tema activo
        RamGaugeArc.Stroke = GetLoadBrush(DashboardViewModel.GetLoadLevel(snap.RamUsagePercent), _currentAccentPrimaryBrush);
        CpuGaugeArc.Stroke = GetLoadBrush(DashboardViewModel.GetLoadLevel(snap.CpuUsagePercent), _currentAccentSecondaryBrush);

        UpdateCircularArc(RamGaugeArc, snap.RamUsagePercent, 126, 126, 58);
        UpdateCircularArc(CpuGaugeArc, snap.CpuUsagePercent, 126, 126, 58);

        // Actualizar estado global de salud
        var (healthLevel, healthTitle) = DashboardViewModel.DescribeHealth(snap.RamUsagePercent, snap.CpuUsagePercent);
        HealthStatusDot.Fill = GetLoadBrush(healthLevel, _currentAccentPrimaryBrush);
        HealthStatusTitle.Text = healthTitle;

        // Gráficos de los últimos 60 segundos
        RenderChart(RamChartCanvas, RamLinePolyline, RamAreaPolygon, _viewModel.RamHistory);
        RenderChart(CpuChartCanvas, CpuLinePolyline, CpuAreaPolygon, _viewModel.CpuHistory);
    }

    private static SolidColorBrush GetLoadBrush(LoadLevel level, SolidColorBrush normalBrush)
    {
        return level switch
        {
            LoadLevel.High => BrushCritical,
            LoadLevel.Moderate => BrushWarning,
            _ => normalBrush
        };
    }

    private static void UpdateCircularArc(Path pathElement, double percentage, double width, double height, double radius)
    {
        double clamped = Math.Clamp(percentage, 0.5, 99.9);
        double angle = (clamped / 100.0) * 360.0;

        double centerX = width / 2.0;
        double centerY = height / 2.0;

        double startAngleRad = -Math.PI / 2.0;
        double endAngleRad = startAngleRad + (angle * Math.PI / 180.0);

        Point startPoint = new(
            centerX + radius * Math.Cos(startAngleRad),
            centerY + radius * Math.Sin(startAngleRad));

        Point endPoint = new(
            centerX + radius * Math.Cos(endAngleRad),
            centerY + radius * Math.Sin(endAngleRad));

        bool isLargeArc = angle > 180.0;

        var arcSegment = new ArcSegment(
            endPoint,
            new Size(radius, radius),
            0,
            isLargeArc,
            SweepDirection.Clockwise,
            true);

        var figure = new PathFigure(startPoint, new[] { arcSegment }, false);
        var geometry = new PathGeometry(new[] { figure });
        pathElement.Data = geometry;
    }

    private static void RenderChart(Canvas canvas, Polyline line, Polygon area, IReadOnlyList<double> values)
    {
        double w = canvas.ActualWidth;
        double h = canvas.ActualHeight;
        if (w <= 10 || h <= 10 || values.Count < 2)
        {
            return;
        }

        var linePoints = new PointCollection(values.Count);
        var areaPoints = new PointCollection(values.Count + 2)
        {
            new Point(0, h)
        };

        double stepX = w / (DashboardViewModel.HistoryMaxPoints - 1);

        for (int i = 0; i < values.Count; i++)
        {
            double x = i * stepX;
            double normalized = Math.Clamp(values[i] / 100.0, 0.0, 1.0);
            double y = h - (normalized * (h - 6)) - 3;

            var pt = new Point(x, y);
            linePoints.Add(pt);
            areaPoints.Add(pt);
        }

        areaPoints.Add(new Point(w, h));

        line.Points = linePoints;
        area.Points = areaPoints;
    }

    private void RamChartCanvas_SizeChanged(object sender, SizeChangedEventArgs e)
    {
        RenderChart(RamChartCanvas, RamLinePolyline, RamAreaPolygon, _viewModel.RamHistory);
    }

    private void CpuChartCanvas_SizeChanged(object sender, SizeChangedEventArgs e)
    {
        RenderChart(CpuChartCanvas, CpuLinePolyline, CpuAreaPolygon, _viewModel.CpuHistory);
    }

    // =========================================================================
    // ACCIONES DE USUARIO (BOTONES DE OPTIMIZACIÓN)
    // =========================================================================

    private async void OneClickOptimizeButton_Click(object sender, RoutedEventArgs e)
    {
        string originalText = OneClickOptimizeButton.Content?.ToString() ?? "🚀 OPTIMIZAR TODO (1-CLIC)";
        OneClickOptimizeButton.Content = "⏳ OPTIMIZANDO SISTEMA...";
        try
        {
            await _viewModel.OneClickOptimizeAsync();
        }
        finally
        {
            OneClickOptimizeButton.Content = originalText;
        }
    }

    private async void ReleaseRamButton_Click(object sender, RoutedEventArgs e)
    {
        await _viewModel.ReleaseRamAsync();
    }

    private async void PurgeStandbyButton_Click(object sender, RoutedEventArgs e)
    {
        await _viewModel.PurgeStandbyAsync();
    }

    private async void ScanDiskCacheButton_Click(object sender, RoutedEventArgs e)
    {
        await _viewModel.ScanCacheAsync();
    }

    private async void CleanDiskCacheButton_Click(object sender, RoutedEventArgs e)
    {
        await _viewModel.CleanCacheAsync();
    }

    private async void TrimSingleProcessButton_Click(object sender, RoutedEventArgs e)
    {
        if (sender is Button { Tag: ProcessMemoryItem item })
        {
            await _viewModel.TrimProcessAsync(item);
        }
    }

    private async void RefreshProcessesButton_Click(object sender, RoutedEventArgs e)
    {
        await _viewModel.RefreshProcessesAsync(requestedByUser: true);
    }

    private void ClearLogButton_Click(object sender, RoutedEventArgs e)
    {
        _viewModel.ClearLog();
    }

    private void AdminElevateButton_Click(object sender, RoutedEventArgs e)
    {
        if (_viewModel.TryRestartAsAdministrator())
        {
            Application.Current.Shutdown();
        }
    }
}
