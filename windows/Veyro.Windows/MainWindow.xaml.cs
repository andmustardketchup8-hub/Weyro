using System.IO;
using System.Windows;
using System.Windows.Media.Imaging;
using System.Windows.Threading;

namespace Veyro.Windows;

public partial class MainWindow : Window
{
    private PairingServer? _server;
    private readonly DispatcherTimer _statusTimer = new() { Interval = TimeSpan.FromMilliseconds(400) };
    private bool _requestShown;
    private long _shownFrameCount;

    public MainWindow()
    {
        InitializeComponent();
        PairCode.Text = Random.Shared.Next(100000, 1000000).ToString();
        ApproveButton.IsEnabled = false;
        ShareButton.IsEnabled = false;
        _statusTimer.Tick += UpdateStatus;
        _statusTimer.Start();
    }

    private void PairButton_Click(object sender, RoutedEventArgs e)
    {
        if (_server is not null)
        {
            _server.Stop();
            _server = null;
            PairButton.Content = "START PAIRING";
            ApproveButton.IsEnabled = false;
            ShareButton.IsEnabled = false;
            ShareButton.Content = "START RECEIVING";
            PreviewImage.Source = null;
            PlaceholderPanel.Visibility = Visibility.Visible;
            FrameStatus.Text = "Waiting for headset…";
            StatusText.Text = "Pairing stopped.";
            _requestShown = false;
            return;
        }

        try
        {
            _server = new PairingServer(PairCode.Text);
            _server.FrameReceived += OnFrameReceived;
            _server.Start();
            PairButton.Content = "STOP PAIRING";
            StatusText.Text = "Pairing is active. Enter this code in Veyro VR on your Quest.";
        }
        catch (Exception ex)
        {
            _server?.Stop();
            _server = null;
            System.Windows.MessageBox.Show("Veyro could not start its local network receiver. Check whether ports 47831 and 47832 are available.\n\n" + ex.Message,
                "Veyro network error", MessageBoxButton.OK, MessageBoxImage.Error);
        }
    }

    private void ApproveButton_Click(object sender, RoutedEventArgs e)
    {
        if (_server is null) return;
        _server.ApprovePairing();
        ApproveButton.IsEnabled = false;
        ShareButton.IsEnabled = true;
        StatusText.Text = "Headset approved. Press Start Receiving, then start casting from the Quest.";
    }

    private void ShareButton_Click(object sender, RoutedEventArgs e)
    {
        if (_server is null || !_server.IsApproved) return;
        bool enable = !_server.IsReceiving;
        _server.SetReceiving(enable);
        ShareButton.Content = enable ? "STOP RECEIVING" : "START RECEIVING";
        StatusText.Text = enable
            ? "Ready. Start casting in Veyro VR on the Quest. The headset will send its live view here."
            : "Receiving paused. Your Quest remains paired.";
    }

    private void OnFrameReceived(byte[] jpeg)
    {
        Dispatcher.BeginInvoke(new Action(() =>
        {
            try
            {
                using var stream = new MemoryStream(jpeg);
                var image = new BitmapImage();
                image.BeginInit();
                image.CacheOption = BitmapCacheOption.OnLoad;
                image.StreamSource = stream;
                image.EndInit();
                image.Freeze();
                PreviewImage.Source = image;
                PlaceholderPanel.Visibility = Visibility.Collapsed;
                _shownFrameCount++;
                FrameStatus.Text = "LIVE · " + _shownFrameCount.ToString("N0") + " frames";
                StatusText.Text = "Receiving live video from your Quest headset.";
            }
            catch (Exception ex)
            {
                FrameStatus.Text = "Frame decode error";
                StatusText.Text = "A frame arrived but could not be displayed: " + ex.Message;
            }
        }), DispatcherPriority.Background);
    }

    private void UpdateStatus(object? sender, EventArgs e)
    {
        if (_server is null) return;
        if (_server.HasPendingRequest && !_requestShown)
        {
            _requestShown = true;
            ApproveButton.IsEnabled = true;
            StatusText.Text = "A Quest headset is requesting to pair. Approve it to continue.";
        }
        if (!_server.HasPendingRequest && !_server.IsApproved)
        {
            _requestShown = false;
            ApproveButton.IsEnabled = false;
        }
        if (_server.IsApproved && !_server.IsReceiving)
            ShareButton.IsEnabled = true;
    }

    protected override void OnClosed(EventArgs e)
    {
        _statusTimer.Stop();
        _server?.Stop();
        base.OnClosed(e);
    }
}