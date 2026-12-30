package top.weixiansen574.hybridfilexfer;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public final class AdbTest {
    public static void verify() throws Exception {
        List<String> commands = new ArrayList<>();
        Adb adb = new Adb() {
            @Override String run(String... args) {
                String command = String.join(" ", args);
                commands.add(command);
                if (command.contains("--list")) return "phone1 tcp:34512 tcp:5740\nphone2 tcp:8080 tcp:8000";
                if (command.contains("tcp:0")) return "* daemon started successfully\n34512";
                return "";
            }
        };
        assert adb.forward("phone1", 5740) == 34512;
        adb.launch("phone1");
        adb.removeForward("phone2", 34512, 5740);
        adb.removeForward("phone1", 8080, 5740);
        adb.removeForward("phone1", 34512, 5740);
        assert commands.size() == 6 : commands;
        assert commands.get(0).equals("-s phone1 forward tcp:0 tcp:5740");
        assert commands.get(1).equals("-s phone1 shell am start -n top.weixiansen574.hybridfilexfer.local/top.weixiansen574.hybridfilexfer.MainActivity");
        assert commands.get(5).equals("-s phone1 forward --remove tcp:34512");
        for (boolean nonZeroExit : new boolean[]{true, false}) {
            commands.clear();
            new Adb() {
                @Override String run(String... args) throws IOException {
                    commands.add(String.join(" ", args));
                    if (commands.size() > 1) return "Starting: Intent";
                    if (nonZeroExit) throw new IOException("Error type 3");
                    return "Error: Activity class does not exist.";
                }
            }.launch("phone1");
            assert commands.size() == 2 && commands.get(0).contains(".local/") : commands;
            assert commands.get(1).equals("-s phone1 shell am start -n top.weixiansen574.hybridfilexfer/.MainActivity");
        }
        commands.clear();
        try {
            new Adb() {
                @Override String run(String... args) throws IOException {
                    commands.add(String.join(" ", args));
                    throw new IOException("device unauthorized");
                }
            }.launch("phone1");
            throw new AssertionError("Unauthorized device was ignored");
        } catch (IOException expected) {
            assert commands.size() == 1 && expected.getMessage().contains("unauthorized");
        }
        try {
            new Adb() { @Override String run(String... args) { return ""; } }.forward("phone", 5740);
            throw new AssertionError("Missing forwarding port accepted");
        } catch (IOException expected) { }
    }
}
