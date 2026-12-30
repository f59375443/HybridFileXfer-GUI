// Windows GUI entry point for the portable build. No PATH lookup or shell commands.
using System;
using System.Diagnostics;
using System.IO;
using System.Windows.Forms;
using System.Reflection;

[assembly: AssemblyTitle("多轨快传")]
[assembly: AssemblyProduct("HybridFileXfer")]

internal static class WindowsLauncher
{
    [STAThread]
    private static int Main(string[] args)
    {
        bool check = args.Length == 1 && args[0] == "--check";
        string root = AppDomain.CurrentDomain.BaseDirectory;
        string java = Path.Combine(root, "runtime", "bin", check ? "java.exe" : "javaw.exe");
        string app = Path.Combine(root, "app");
        try
        {
            foreach (string file in new[] { java, Path.Combine(app, "HybridFileXfer.jar"), Path.Combine(app, "flatlaf.jar") })
            {
                if (!File.Exists(file))
                    throw new FileNotFoundException("请先完整解压程序包，保留 app 和 runtime 文件夹。\n缺少 " + file);
            }
            ProcessStartInfo start = new ProcessStartInfo {
                FileName = java,
                WorkingDirectory = app,
                UseShellExecute = false,
                CreateNoWindow = true,
                Arguments = "-Dfile.encoding=UTF-8 -jar HybridFileXfer.jar" + (check ? " --check" : " --gui"),
                RedirectStandardOutput = check,
                RedirectStandardError = check
            };
            using (Process child = Process.Start(start))
            {
                if (check)
                {
                    child.OutputDataReceived += (sender, e) => { if (e.Data != null) Console.WriteLine(e.Data); };
                    child.ErrorDataReceived += (sender, e) => { if (e.Data != null) Console.Error.WriteLine(e.Data); };
                    child.BeginOutputReadLine();
                    child.BeginErrorReadLine();
                }
                child.WaitForExit();
                if (child.ExitCode != 0 && !check)
                    throw new Exception("运行环境退出，错误代码 " + child.ExitCode + "。请确认已完整解压程序包。");
                return child.ExitCode;
            }
        }
        catch (Exception e)
        {
            if (check) Console.Error.WriteLine(e.Message);
            else MessageBox.Show(e.Message, "多轨快传", MessageBoxButtons.OK, MessageBoxIcon.Error);
            return 1;
        }
    }
}
