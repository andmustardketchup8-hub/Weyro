using System.IO;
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
    private bool _pairingEnabled, _pending, _approved, _receiving;
    private string _clientId = "";

    public event Action<byte[]>? FrameReceived;
    public PairingServer(string pairCode) => _pairCode = pairCode;
    public bool HasPendingRequest { get { lock (_gate) return _pending && !_approved; } }
    public bool IsApproved { get { lock (_gate) return _approved; } }
    public bool IsReceiving { get { lock (_gate) return _receiving; } }

    public void Start()
    {
        _stop = new CancellationTokenSource();
        _listener = new TcpListener(IPAddress.Any, HttpPort);
        _listener.Start();
        _udp = new UdpClient(new IPEndPoint(IPAddress.Any, DiscoveryPort)) { EnableBroadcast = true };
        lock (_gate) _pairingEnabled = true;
        _ = AcceptLoopAsync(_stop.Token);
        _ = DiscoveryLoopAsync(_stop.Token);
    }

    public void ApprovePairing() { lock (_gate) { if (_pending) _approved = true; } }
    public void SetReceiving(bool enabled)
    {
        lock (_gate) _receiving = enabled && _approved;
    }

    public void Stop()
    {
        lock (_gate)
        {
            _pairingEnabled = _receiving = _pending = _approved = false;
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
                string[] parts = Encoding.UTF8.GetString(packet.Buffer).Split('|');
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
                if (requestParts.Length < 2) return;
                string method = requestParts[0];
                string target = requestParts[1];
                var headers = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
                while (true)
                {
                    string line = await ReadLineAsync(stream, token);
                    if (line.Length == 0) break;
                    int colon = line.IndexOf(':');
                    if (colon > 0) headers[line[..colon].Trim()] = line[(colon + 1)..].Trim();
                }

                if (!Uri.TryCreate("http://veyro.local" + target, UriKind.Absolute, out Uri? uri))
                {
                    await WriteResponseAsync(stream, 400, "Bad Request", "text/plain", "Bad request", token);
                    return;
                }
                Dictionary<string, string> query = ParseQuery(uri.Query);
                string clientId = query.GetValueOrDefault("client", "");

                if (method == "GET" && uri.AbsolutePath == "/pair")
                {
                    bool valid;
                    lock (_gate)
                    {
                        valid = _pairingEnabled && query.GetValueOrDefault("code", "") == _pairCode &&
                                !string.IsNullOrWhiteSpace(clientId);
                        if (valid)
                        {
                            _clientId = clientId;
                            _pending = true;
                            _approved = _receiving = false;
                        }
                    }
                    if (!valid)
                    {
                        await WriteResponseAsync(stream, 403, "Forbidden", "application/json", "{\"ok\":false}", token);
                        return;
                    }
                    await WriteJsonAsync(stream, new { ok = true, state = "pending" }, token);
                    return;
                }

                if (method == "GET" && uri.AbsolutePath == "/state")
                {
                    await WriteJsonAsync(stream, new { state = GetState(clientId) }, token);
                    return;
                }

                if (method == "POST" && uri.AbsolutePath == "/frame")
                {
                    bool allowed;
                    lock (_gate) allowed = clientId == _clientId && _approved && _receiving && _pairingEnabled;
                    if (!allowed)
                    {
                        await WriteResponseAsync(stream, 409, "Conflict", "text/plain", "Receiver is not ready", token);
                        return;
                    }
                    if (!headers.TryGetValue("Content-Length", out string? lengthText) ||
                        !int.TryParse(lengthText, out int length) || length <= 0 || length > 12_000_000)
                    {
                        await WriteResponseAsync(stream, 413, "Payload Too Large", "text/plain", "Invalid frame size", token);
                        return;
                    }
                    byte[] frame = new byte[length];
                    await ReadExactlyAsync(stream, frame, token);
                    FrameReceived?.Invoke(frame);
                    await WriteResponseAsync(stream, 200, "OK", "text/plain", "OK", token);
                    return;
                }

                await WriteResponseAsync(stream, 404, "Not Found", "text/plain", "Not found", token);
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
            if (clientId != _clientId || !_pending || !_pairingEnabled) return "disconnected";
            if (!_approved) return "pending";
            return _receiving ? "ready" : "paired";
        }
    }

    private static async Task ReadExactlyAsync(Stream stream, byte[] buffer, CancellationToken token)
    {
        int offset = 0;
        while (offset < buffer.Length)
        {
            int read = await stream.ReadAsync(buffer.AsMemory(offset, buffer.Length - offset), token);
            if (read == 0) throw new EndOfStreamException("Frame upload ended early.");
            offset += read;
        }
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
            if (count == 0) return bytes.Count == 0 ? "" : Encoding.ASCII.GetString(bytes.ToArray());
            if (one[0] == 10) break;
            if (one[0] != 13) bytes.Add(one[0]);
            if (bytes.Count > 8192) throw new IOException("HTTP header line too long.");
        }
        return Encoding.ASCII.GetString(bytes.ToArray());
    }

    private static Task WriteJsonAsync(Stream stream, object value, CancellationToken token) =>
        WriteResponseAsync(stream, 200, "OK", "application/json", JsonSerializer.Serialize(value), token);

    private static async Task WriteResponseAsync(Stream stream, int status, string reason, string contentType, string body, CancellationToken token)
    {
        byte[] bytes = Encoding.UTF8.GetBytes(body);
        byte[] header = Encoding.ASCII.GetBytes(
            "HTTP/1.1 " + status + " " + reason + "\r\nContent-Type: " + contentType + "; charset=utf-8\r\n" +
            "Content-Length: " + bytes.Length + "\r\nConnection: close\r\n\r\n");
        await stream.WriteAsync(header, token);
        await stream.WriteAsync(bytes, token);
    }
}