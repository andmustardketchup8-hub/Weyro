using System.Windows;
using System.Security.Cryptography;

namespace Veyro.Windows;
public partial class MainWindow : Window
{
    private bool _sharing;
    public MainWindow()
    {
        InitializeComponent();
        PairCode.Text = RandomNumberGenerator.GetInt32(100000, 1000000).ToString();
    }
    private void ShareButton_Click(object sender, RoutedEventArgs e)
    {
        _sharing = !_sharing;
        ShareButton.Content = _sharing ? "STOP SHARING" : "START SHARING";
        StatusText.Text = _sharing ? "Sharing is not active yet: streaming transport is still being implemented." : "Ready to pair · Local network mode";
    }
}
