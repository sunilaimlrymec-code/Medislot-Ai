using System.Collections.Concurrent;
using System.Diagnostics;
using System.Text.RegularExpressions;

public sealed class Phase5PublicationDiagnostics
{
    private static readonly Regex Event = new Regex(
        @"(?:^| : )(PHASE5_PUBLICATION (?:doctor (?:configuration_missing|response_mismatch|http_error|timeout|connection_failure|finalization_failure)|appointment (?:repository_failure|transaction_failure|transaction_rollback)) [0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12} [1-9][0-9]{0,18} (?:0|[45][0-9]{2}))$");
    private readonly ConcurrentQueue<string> events = new ConcurrentQueue<string>();

    public static string Sanitize(string line)
    {
        if (line == null) return null;
        var match = Event.Match(line);
        return match.Success ? match.Groups[1].Value : null;
    }

    public void Attach(Process process)
    {
        process.OutputDataReceived += (sender, line) => { Record(line.Data); };
        process.ErrorDataReceived += (sender, line) => { Record(line.Data); };
        process.BeginOutputReadLine();
        process.BeginErrorReadLine();
    }

    private void Record(string line)
    {
        var safe = Sanitize(line);
        if (safe != null) events.Enqueue(safe);
    }

    public string[] Snapshot()
    {
        return events.ToArray();
    }
}
