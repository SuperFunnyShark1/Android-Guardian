# Rebuilds android/app/src/main/assets/adult_domains.bin from maintained NSFW domain lists.
# Re-run it (then rebuild the app) whenever you want the newest sites included.
#
# Sources: OISD NSFW (https://oisd.nl, GPL-3.0) and
#          HaGeZi NSFW (https://github.com/hagezi/dns-blocklists, GPL-3.0)
#
# File format (little-endian): "AGAD", int32 version, int64 build time (epoch s), int32 count,
# int32 reserved, then `count` ascending signed int64 FNV-1a hashes of lowercase ASCII domains.
param(
    [string]$SourceDir = "",     # Use already-downloaded oisd.txt / hagezi.txt instead of fetching
    [int]$MinimumDomains = 400000
)

$ErrorActionPreference = "Stop"
$ProgressPreference = "SilentlyContinue"
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RepoRoot = Split-Path -Parent $ScriptDir
$OutFile = Join-Path $RepoRoot "android\app\src\main\assets\adult_domains.bin"
$ExcludeFile = Join-Path $ScriptDir "adult_blocklist_exclude.txt"

$sources = [ordered]@{
    "oisd.txt"   = "https://nsfw.oisd.nl/domainswild2"
    "hagezi.txt" = "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/nsfw-onlydomains.txt"
}

Add-Type -TypeDefinition @'
using System;
using System.Collections.Generic;
using System.IO;
using System.Text.RegularExpressions;

public static class AdultListBuilder
{
    static readonly Regex Valid = new Regex(@"^[a-z0-9_]([a-z0-9._-]*[a-z0-9_])?\.[a-z0-9-]{2,}$", RegexOptions.Compiled);

    public static int ReadInto(string path, HashSet<string> target)
    {
        int n = 0;
        foreach (string raw in File.ReadLines(path))
        {
            string d = raw.Trim().TrimEnd('.').ToLowerInvariant();
            if (d.Length == 0 || d[0] == '#') continue;
            if (d.StartsWith("*.")) d = d.Substring(2);
            if (d.StartsWith("www.") && d.IndexOf('.', 4) > 0) d = d.Substring(4);
            if (!Valid.IsMatch(d)) continue;
            target.Add(d);
            n++;
        }
        return n;
    }

    static long Hash(string s)
    {
        unchecked
        {
            ulong h = 0xcbf29ce484222325UL;
            foreach (char c in s) { h ^= (byte)c; h *= 1099511628211UL; }
            return (long)h;
        }
    }

    public static int Write(HashSet<string> domains, string path)
    {
        var hashes = new List<long>(domains.Count);
        foreach (string d in domains)
        {
            // Subdomains of a listed domain are already covered by the parent lookup.
            bool covered = false;
            int dot = d.IndexOf('.');
            while (dot >= 0)
            {
                string parent = d.Substring(dot + 1);
                if (parent.IndexOf('.') < 0) break;
                if (domains.Contains(parent)) { covered = true; break; }
                dot = d.IndexOf('.', dot + 1);
            }
            if (!covered) hashes.Add(Hash(d));
        }
        long[] sorted = new HashSet<long>(hashes).ToArrayCompat();
        Array.Sort(sorted);

        string tmp = path + ".tmp";
        using (var w = new BinaryWriter(File.Create(tmp)))
        {
            w.Write(new byte[] { (byte)'A', (byte)'G', (byte)'A', (byte)'D' });
            w.Write(1);
            w.Write((long)(DateTime.UtcNow - new DateTime(1970, 1, 1, 0, 0, 0, DateTimeKind.Utc)).TotalSeconds);
            w.Write(sorted.Length);
            w.Write(0);
            foreach (long h in sorted) w.Write(h);
        }
        if (File.Exists(path)) File.Delete(path);
        File.Move(tmp, path);
        return sorted.Length;
    }

    static long[] ToArrayCompat(this HashSet<long> set)
    {
        var a = new long[set.Count];
        set.CopyTo(a);
        return a;
    }
}
'@

$tempDir = $null
try {
    if ([string]::IsNullOrWhiteSpace($SourceDir)) {
        $tempDir = Join-Path $env:TEMP ("ag_adult_lists_" + [guid]::NewGuid().ToString("N"))
        New-Item -ItemType Directory -Force -Path $tempDir | Out-Null
        $SourceDir = $tempDir
        foreach ($name in $sources.Keys) {
            Write-Host "Downloading $($sources[$name])"
            Invoke-WebRequest -UseBasicParsing $sources[$name] -OutFile (Join-Path $SourceDir $name) -TimeoutSec 120
        }
    }

    $domains = New-Object 'System.Collections.Generic.HashSet[string]'
    foreach ($name in $sources.Keys) {
        $count = [AdultListBuilder]::ReadInto((Join-Path $SourceDir $name), $domains)
        Write-Host "  ${name}: $count domains"
        if ($count -lt 100000) { throw "$name looks truncated or changed format; keeping the existing blocklist." }
    }

    $excluded = 0
    foreach ($line in [IO.File]::ReadAllLines($ExcludeFile)) {
        $entry = $line.Trim().ToLowerInvariant()
        if ($entry -and -not $entry.StartsWith("#") -and $domains.Remove($entry)) { $excluded++ }
    }
    Write-Host "  excluded as not adult: $excluded"

    if ($domains.Count -lt $MinimumDomains) {
        throw "Only $($domains.Count) domains after merging (expected at least $MinimumDomains); keeping the existing blocklist."
    }

    $written = [AdultListBuilder]::Write($domains, $OutFile)
    Write-Host ("Wrote {0:N0} domains ({1:N2} MB) to {2}" -f $written, ((Get-Item $OutFile).Length / 1MB), $OutFile)
} finally {
    if ($tempDir -and (Test-Path $tempDir)) { Remove-Item -Recurse -Force $tempDir }
}
