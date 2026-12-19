using System.Windows;
using System.Windows.Threading;

namespace Veyro.Windows;

public partial class MainWindow : Window
{
    private PairingServer? _server;
    private readonly DispatcherTimer _statusTimer = new() { Interval = TimeSpan.FromMilliseconds(400) };
    private bool _requestShown;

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
            ShareButton.Content = "START SHARING";
            StatusText.Text = "Pairing stopped.";
            _requestShown = false;
            return;
        }

        try
        {
            _server = new PairingServer(PairCode.Text);
            _server.Start();
            PairButton.Content = "STOP PAIRING";
            StatusText.Text = "Pairing is active. Open Veyro VR and enter the six-digit code.";
        }
        catch (Exception ex)
        {
            _server?.Stop();
            _server = null;
            System.Windows.MessageBox.Show("Veyro could not start its local network service. Check whether ports 47831 and 47832 are available.\n\n" + ex.Message, "Veyro network error", MessageBoxButton.OK, MessageBoxImage.Error);
        }
    }

    private void ApproveButton_Click(object sender, RoutedEventArgs e)
    {
        if (_server is null) return;
        _server.ApprovePairing();
        ApproveButton.IsEnabled = false;
        ShareButton.IsEnabled = true;
        StatusText.Text = "Headset approved. Press Start Sharing when you are ready.";
    }

    private void ShareButton_Click(object sender, RoutedEventArgs e)
    {
        if (_server is null || !_server.IsApproved) return;
        bool enable = !_server.IsSharing;
        _server.SetSharing(enable);
        ShareButton.Content = enable ? "STOP SHARING" : "START SHARING";
        StatusText.Text = enable
            ? "Sharing is live on the local network. The headset must accept the viewing request."
            : "Sharing stopped. The headset is still paired.";
    }

    private void UpdateStatus(object? sender, EventArgs e)
    {
        if (_server is null) return;
        if (_server.HasPendingRequest && !_requestShown)
        {
            _requestShown = true;
            ApproveButton.IsEnabled = true;
            StatusText.Text = "A headset is requesting to pair. Press Approve Headset to continue.";
        }
        if (!_server.HasPendingRequest && !_server.IsApproved)
        {
            _requestShown = false;
            ApproveButton.IsEnabled = false;
        }
        if (_server.IsApproved && !_server.IsSharing)
        {
            ShareButton.IsEnabled = true;
        }
    }

    protected override void OnClosed(EventArgs e)
    {
        _statusTimer.Stop();
        _server?.Stop();
        base.OnClosed(e);
    }
}