using System.Drawing;
using System.Drawing.Imaging;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;

namespace Veyro.Windows;

public sealed class PairingServer
{
    private const int HttpPort = 47831;
    private const int DiscoveryPort = 47832;
    private readonly string _pairCode;
    private readonly object _gate = new();
    private TcpListener? _listener;
    private UdpClient? _udp;
    private CancellationTokenSource? _stop;
    private bool _pairingEnabled;
    private bool _pending;
    private bool _approved;
    private bool _sharing;
    private bool _accepted;
    private bool _declined;
    private string _clientId = "";

    public PairingServer(string pairCode) => _pairCode = pairCode;

    public bool HasPendingRequest { get { lock (_gate) return _pending && !_approved; } }
    public bool IsApproved { get { lock (_gate) return _approved; } }
    public bool IsSharing { get { lock (_gate) return _sharing; } }

    public void Start()
    {
        _stop = new CancellationTokenSource();
        _listener = new TcpListener(IPAddress.Any, HttpPort);
        _listener.Start();
        _udp = new UdpClient(new IPEndPoint(IPAddress.Any, DiscoveryPort));
        _udp.EnableBroadcast = true;
        lock (_gate) _pairingEnabled = true;
        _ = AcceptLoopAsync(_stop.Token);
        _ = DiscoveryLoopAsync(_stop.Token);
    }

    public void ApprovePairing()
    {
        lock (_gate)
        {
            if (_pending) _approved = true;
        }
    }

    public void SetSharing(bool enabled)
    {
        lock (_gate)
        {
            _sharing = enabled && _approved && !_declined;
            if (!_sharing) _accepted = false;
        }
    }

    public void Stop()
    {
        lock (_gate)
        {
            _pairingEnabled = false;
            _sharing = false;
            _pending = false;
            _approved = false;
            _accepted = false;
            _declined = false;
            _clientId = "";
        }
        try { _stop?.Cancel(); } catch { }
        try { _listener?.Stop(); } catch { }
        try { _udp?.Close(); } catch { }
        _stop?.Dispose();
        _stop = null;
        _listener = null;
        _udp = null;
    }

    private async Task AcceptLoopAsync(CancellationToken token)
    {
        try
        {
            while (!token.IsCancellationRequested)
            {
                TcpClient client = await _listener!.AcceptTcpClientAsync(token);
                _ = HandleClientAsync(client, token);
            }
        }
        catch (OperationCanceledException) { }
        catch (ObjectDisposedException) { }
        catch (SocketException) when (token.IsCancellationRequested) { }
    }

    private async Task DiscoveryLoopAsync(CancellationToken token)
    {
        try
        {
            while (!token.IsCancellationRequested)
            {
                UdpReceiveResult packet = await _udp!.ReceiveAsync(token);
                string message = Encoding.UTF8.GetString(packet.Buffer);
                string[] parts = message.Split('|');
                bool enabled;
                lock (_gate) enabled = _pairingEnabled;
                if (!enabled || parts.Length < 2 || parts[0] != "VEYRO_DISCOVER" || parts[1] != _pairCode) continue;

                string ip = GetLocalAddressFor(packet.RemoteEndPoint.Address);
                byte[] reply = Encoding.UTF8.GetBytes("VEYRO_HOST|" + ip + "|" + HttpPort);
                await _udp.SendAsync(reply, packet.RemoteEndPoint, token);
            }
        }
        catch (OperationCanceledException) { }
        catch (ObjectDisposedException) { }
        catch (SocketException) when (token.IsCancellationRequested) { }
    }

    private static string GetLocalAddressFor(IPAddress remoteAddress)
    {
        try
        {
            using var route = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp);
            route.Connect(new IPEndPoint(remoteAddress, 9));
            return ((IPEndPoint)route.LocalEndPoint!).Address.ToString();
        }
        catch { return "127.0.0.1"; }
    }

    private async Task HandleClientAsync(TcpClient client, CancellationToken token)
    {
        using (client)
        {
            try
            {
                NetworkStream stream = client.GetStream();
                string requestLine = await ReadLineAsync(stream, token);
                if (string.IsNullOrWhiteSpace(requestLine)) return;
                string[] requestParts = requestLine.Split(' ');
                if (requestParts.Length < 2 || requestParts[0] != "GET")
                {
                    await WriteResponseAsync(stream, 405, "Method Not Allowed", "text/plain", "GET only", token);
                    return;
                }
                string target = requestParts[1];
                while (!string.IsNullOrEmpty(await ReadLineAsync(stream, token))) { }
                if (!Uri.TryCreate("http://veyro.local" + target, UriKind.Absolute, out Uri? uri))
                {
                    await WriteResponseAsync(stream, 400, "Bad Request", "text/plain", "Bad request", token);
                    return;
                }

                Dictionary<string, string> query = ParseQuery(uri.Query);
                string clientId = query.GetValueOrDefault("client", "");
                switch (uri.AbsolutePath)
                {
                    case "/pair":
                    {
                        string code = query.GetValueOrDefault("code", "");
                        lock (_gate)
                        {
                            if (!_pairingEnabled || code != _pairCode)
                            {
                                _ = WriteResponseAsync(stream, 403, "Forbidden", "application/json", "{\"ok\":false}", token);
                                return;
                            }
                            _clientId = clientId;
                            _pending = true;
                            _approved = false;
                            _sharing = false;
                            _accepted = false;
                            _declined = false;
                        }
                        await WriteJsonAsync(stream, new { ok = true, state = "pending" }, token);
                        return;
                    }
                    case "/state":
                    {
                        string state = GetState(clientId);
                        await WriteJsonAsync(stream, new { state }, token);
                        return;
                    }
                    case "/consent":
                    {
                        bool accept = query.GetValueOrDefault("accept", "0") == "1";
                        lock (_gate)
                        {
                            if (clientId != _clientId || !_approved || !_sharing)
                            {
                                await WriteResponseAsync(stream, 409, "Conflict", "application/json", "{\"ok\":false}", token);
                                return;
                            }
                            _accepted = accept;
                            _declined = !accept;
                        }
                        await WriteJsonAsync(stream, new { ok = true }, token);
                        return;
                    }
                    case "/stream":
                    {
                        bool allowed;
                        lock (_gate) allowed = clientId == _clientId && _approved && _sharing && _accepted && !_declined;
                        if (!allowed)
                        {
                            await WriteResponseAsync(stream, 403, "Forbidden", "text/plain", "Viewing has not been accepted", token);
                            return;
                        }
                        await StreamScreenAsync(stream, clientId, token);
                        return;
                    }
                    default:
                        await WriteResponseAsync(stream, 404, "Not Found", "text/plain", "Not found", token);
                        return;
                }
            }
            catch (OperationCanceledException) { }
            catch (IOException) { }
            catch (SocketException) { }
            catch (Exception) { }
        }
    }

    private string GetState(string clientId)
    {
        lock (_gate)
        {
            if (clientId != _clientId || !_pending) return "disconnected";
            if (_declined) return "declined";
            if (!_approved) return "pending";
            if (!_sharing) return "paired";
            return _accepted ? "streaming" : "offer";
        }
    }

    private async Task StreamScreenAsync(NetworkStream stream, string clientId, CancellationToken token)
    {
        byte[] header = Encoding.ASCII.GetBytes(
            "HTTP/1.1 200 OK\r\n" +
            "Cache-Control: no-store, no-cache, must-revalidate\r\n" +
            "Pragma: no-cache\r\n" +
            "Connection: close\r\n" +
            "Content-Type: multipart/x-mixed-replace; boundary=veyroframe\r\n\r\n");
        await stream.WriteAsync(header, token);
        while (!token.IsCancellationRequested)
        {
            bool active;
            lock (_gate) active = clientId == _clientId && _sharing && _accepted && !_declined;
            if (!active) break;
            try
            {
                byte[] jpeg = CaptureJpeg();
                byte[] partHeader = Encoding.ASCII.GetBytes(
                    "--veyroframe\r\nContent-Type: image/jpeg\r\nContent-Length: " +
                    jpeg.Length + "\r\n\r\n");
                await stream.WriteAsync(partHeader, token);
                await stream.WriteAsync(jpeg, token);
                await stream.WriteAsync(Encoding.ASCII.GetBytes("\r\n"), token);
                await Task.Delay(100, token);
            }
            catch (OperationCanceledException) { break; }
            catch { break; }
        }
    }

    private static byte[] CaptureJpeg()
    {
        Rectangle bounds = System.Windows.Forms.Screen.PrimaryScreen?.Bounds ?? new Rectangle(0, 0, 1280, 720);
        using var bitmap = new Bitmap(bounds.Width, bounds.Height, PixelFormat.Format24bppRgb);
        using (Graphics graphics = Graphics.FromImage(bitmap))
        {
            graphics.CopyFromScreen(bounds.Left, bounds.Top, 0, 0, bounds.Size);
        }

        using var output = new MemoryStream();
        ImageCodecInfo codec = ImageCodecInfo.GetImageEncoders().First(x => x.MimeType == "image/jpeg");
        using var parameters = new EncoderParameters(1);
        parameters.Param[0] = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, 62L);
        bitmap.Save(output, codec, parameters);
        return output.ToArray();
    }

    private static Dictionary<string, string> ParseQuery(string query)
    {
        var values = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        foreach (string item in query.TrimStart('?').Split('&', StringSplitOptions.RemoveEmptyEntries))
        {
            string[] pair = item.Split('=', 2);
            values[Uri.UnescapeDataString(pair[0].Replace('+', ' '))] =
                pair.Length > 1 ? Uri.UnescapeDataString(pair[1].Replace('+', ' ')) : "";
        }
        return values;
    }

    private static async Task<string> ReadLineAsync(Stream stream, CancellationToken token)
    {
        var bytes = new List<byte>();
        byte[] one = new byte[1];
        while (true)
        {
            int count = await stream.ReadAsync(one.AsMemory(0, 1), token);
            if (count == 0) break;
            if (one[0] == 10) break;
            if (one[0] != 13) bytes.Add(one[0]);
            if (bytes.Count > 8192) throw new IOException("HTTP header line too long.");
        }
        return Encoding.ASCII.GetString(bytes.ToArray());
    }

    private static async Task WriteJsonAsync(Stream stream, object value, CancellationToken token)
    {
        await WriteResponseAsync(stream, 200, "OK", "application/json", JsonSerializer.Serialize(value), token);
    }

    private static async Task WriteResponseAsync(Stream stream, int status, string reason, string contentType, string body, CancellationToken token)
    {
        byte[] bytes = Encoding.UTF8.GetBytes(body);
        byte[] header = Encoding.ASCII.GetBytes(
            "HTTP/1.1 " + status + " " + reason + "\r\n" +
            "Content-Type: " + contentType + "; charset=utf-8\r\n" +
            "Content-Length: " + bytes.Length + "\r\n" +
            "Connection: close\r\n\r\n");
        await stream.WriteAsync(header, token);
        await stream.WriteAsync(bytes, token);
    }
}