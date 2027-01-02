// VoiceRead PC companion.
//
// One program for Windows and Linux that runs the companion and gives it a face:
//   - reads settings.txt, downloads the models, starts the speech server and the director,
//     and starts them again if they stop;
//   - serves a control page to this computer only (http://127.0.0.1:8764) with the address and
//     pairing code, a switch for every setting, download progress, start/stop and the logs;
//   - can register itself to start when the PC boots.
//
//   voiceread-companion                    run here, in this window, until Ctrl+C
//   voiceread-companion --open             open the control page, starting the companion in the background if needed
//   voiceread-companion --service          run with no window (what the boot start uses)
//   voiceread-companion --install-startup  start when the PC boots (administrator / root)
//   voiceread-companion --remove-startup   stop doing that           (administrator / root)
//   voiceread-companion --stop             ask a running companion to end
//
// The control page is answered on 127.0.0.1 only, and only to a browser showing the page itself:
// a page from any other site is refused (see guard()), because the page can read the pairing code
// and switch it off.

#include "platform.h"

#include "httplib.h"
#include "yyjson.h"

#include <atomic>
#include <cctype>
#include <chrono>
#include <csignal>
#include <ctime>
#include <filesystem>
#include <fstream>
#include <mutex>
#include <random>
#include <sstream>
#include <thread>

namespace fs = std::filesystem;

static const char * const APP_ID          = "voiceread-companion";
static const char * const TASK_NAME       = "VoiceRead Companion";
static const char * const UNIT_NAME       = "voiceread-companion.service";
static const char * const UNIT_PATH       = "/etc/systemd/system/voiceread-companion.service";
static const char * const SPEECH_URL      = "https://huggingface.co/Serveurperso/Qwen3-TTS-GGUF/resolve/main";
static const char * const DIRECTOR_URL    = "https://huggingface.co/unsloth/Qwen3.5-4B-GGUF/resolve/main";
static const char * const DIRECTOR_MODEL  = "Qwen3.5-4B-Q4_K_M.gguf";
static const char * const CODEC_FILE      = "qwen-tokenizer-12hz-Q8_0.gguf";

static std::string g_self;  // full path of this program
static std::string g_home;  // its folder, which is also the working directory
static std::string g_mode = "foreground";  // foreground | background | service

// ------------------------------------------------------------------ small helpers

static std::string trim(const std::string & s) {
    size_t a = s.find_first_not_of(" \t\r\n");
    if (a == std::string::npos) {
        return "";
    }
    size_t b = s.find_last_not_of(" \t\r\n");
    return s.substr(a, b - a + 1);
}

static std::string json_string(const std::string & s) {
    std::string out = "\"";
    for (unsigned char c : s) {
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20) {
                    char buf[8];
                    snprintf(buf, sizeof(buf), "\\u%04x", c);
                    out += buf;
                } else {
                    out += (char) c;
                }
        }
    }
    return out + "\"";
}

static long long file_size(const std::string & path) {
    std::error_code ec;
    auto            n = fs::file_size(fs::u8path(path), ec);
    return ec ? -1 : (long long) n;
}

static bool file_exists(const std::string & path) {
    std::error_code ec;
    return fs::exists(fs::u8path(path), ec);
}

static std::string read_file(const std::string & path) {
    std::ifstream     in(fs::u8path(path), std::ios::binary);
    std::stringstream ss;
    ss << in.rdbuf();
    return ss.str();
}

static bool write_file(const std::string & path, const std::string & content) {
    std::ofstream out(fs::u8path(path), std::ios::binary | std::ios::trunc);
    out << content;
    return (bool) out;
}

// The end of a file, for showing a log: at most `max_bytes`, starting at a line.
static std::string tail_of(const std::string & path, long long max_bytes) {
    std::ifstream in(fs::u8path(path), std::ios::binary);
    if (!in) {
        return "";
    }
    in.seekg(0, std::ios::end);
    long long size = (long long) in.tellg();
    long long from = size > max_bytes ? size - max_bytes : 0;
    in.seekg(from);
    std::string text((size_t) (size - from), '\0');
    in.read(&text[0], (std::streamsize) text.size());
    if (from > 0) {
        size_t nl = text.find('\n');
        if (nl != std::string::npos) {
            text.erase(0, nl + 1);
        }
    }
    return text;
}

static std::string random_text(const char * alphabet, int length) {
    std::random_device                 rd;
    std::uniform_int_distribution<int> pick(0, (int) strlen(alphabet) - 1);
    std::string                        out;
    for (int i = 0; i < length; i++) {
        out += alphabet[pick(rd)];
    }
    return out;
}

static std::mutex g_log_mu;

// What the companion itself has to say goes to companion.log, and to the window when there is one.
static void say(const std::string & line) {
    std::lock_guard<std::mutex> lock(g_log_mu);
    time_t                      t = time(nullptr);
    char                        stamp[32];
    strftime(stamp, sizeof(stamp), "%Y-%m-%d %H:%M:%S", localtime(&t));
    std::ofstream out("companion.log", std::ios::app);
    out << stamp << "  " << line << "\n";
    if (g_mode == "foreground") {
        printf("%s\n", line.c_str());
        fflush(stdout);
    }
}

// A log that has grown large is set aside (one older copy is kept) before a program is started.
static void rotate(const std::string & path) {
    if (file_size(path) > 8 * 1024 * 1024) {
        std::error_code ec;
        fs::rename(fs::u8path(path), fs::u8path(path + ".old"), ec);
    }
}

// ------------------------------------------------------------------ settings

static bool is_yes_no(const std::string & v) {
    return v == "0" || v == "1";
}
static bool is_port(const std::string & v) {
    if (v.empty() || v.size() > 5 || v.find_first_not_of("0123456789") != std::string::npos) {
        return false;
    }
    int n = atoi(v.c_str());
    return n >= 1024 && n <= 65000;
}
static bool is_device(const std::string & v) {
    return v == "CPU" || (v.size() == 7 && v.compare(0, 6, "Vulkan") == 0 && v[6] >= '0' && v[6] <= '9');
}
static bool is_name(const std::string & v) {
    if (v.size() > 40) {
        return false;
    }
    for (unsigned char c : v) {
        if (c < 0x20 || c == '"' || c == '\\') {
            return false;
        }
    }
    return true;
}
// A model file inside the models folder: a plain file name, never a path.
static bool is_model_file(const std::string & v) {
    if (v.size() < 6 || v.size() > 120 || v.compare(v.size() - 5, 5, ".gguf") != 0 || v[0] == '.' || v.find("..") != std::string::npos) {
        return false;
    }
    return v.find_first_not_of("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789._-") == std::string::npos;
}

struct SettingDef {
    const char * name;
    const char * fallback;
    bool (*valid)(const std::string &);
    bool can_be_empty;
};

static const SettingDef SETTINGS[] = {
    { "VOICEREAD_PAIRING", "1", is_yes_no, false },
    { "VOICEREAD_PORT", "8765", is_port, false },
    { "VOICEREAD_PANEL_PORT", "8764", is_port, false },
    { "VOICEREAD_MODEL", "1.7b", [](const std::string & v) { return v == "1.7b" || v == "0.6b"; }, false },
    { "VOICEREAD_QUANT", "Q8_0", [](const std::string & v) { return v == "Q8_0" || v == "Q4_K_M"; }, false },
    { "VOICEREAD_DEVICE", "", is_device, true },
    { "VOICEREAD_DESIGN", "1", is_yes_no, false },
    { "VOICEREAD_DESIGN_DEVICE", "CPU", is_device, false },
    { "VOICEREAD_DIRECTOR", "1", is_yes_no, false },
    { "VOICEREAD_DIRECTOR_DEVICE", "", [](const std::string & v) { return v == "CPU"; }, true },
    { "VOICEREAD_DIRECTOR_MODEL", DIRECTOR_MODEL, is_model_file, false },
    { "VOICEREAD_WEB", "1", is_yes_no, false },
    { "VOICEREAD_DISCOVERY", "1", is_yes_no, false },
    { "VOICEREAD_NAME", "", is_name, true },
};

static const SettingDef * setting_def(const std::string & name) {
    for (const SettingDef & d : SETTINGS) {
        if (name == d.name) {
            return &d;
        }
    }
    return nullptr;
}

// "  VOICEREAD_PORT = 9000  " -> name and value. Nothing else in the file means anything.
static bool parse_setting_line(const std::string & line, std::string & name, std::string & value) {
    std::string t  = trim(line);
    size_t      eq = t.find('=');
    if (eq == std::string::npos || t.compare(0, 10, "VOICEREAD_") != 0) {
        return false;
    }
    name = trim(t.substr(0, eq));
    if (name.find_first_not_of("ABCDEFGHIJKLMNOPQRSTUVWXYZ_") != std::string::npos) {
        return false;
    }
    value = trim(t.substr(eq + 1));
    return true;
}

struct Settings {
    std::map<std::string, std::string> values;  // what is in force
    std::vector<std::string>           locked;  // set in the environment, which wins over the file
    std::vector<std::string>           ignored;  // lines in the file with a value that makes no sense

    std::string get(const char * name) const {
        auto it = values.find(name);
        return it == values.end() ? "" : it->second;
    }
    bool on(const char * name) const { return get(name) != "0"; }
};

static Settings load_settings() {
    Settings                           s;
    std::map<std::string, std::string> file;
    std::istringstream                 in(read_file("settings.txt"));
    std::string                        line, name, value;
    while (std::getline(in, line)) {
        if (parse_setting_line(line, name, value) && !file.count(name)) {
            file[name] = value;
        }
    }
    for (const SettingDef & d : SETTINGS) {
        std::string v      = d.fallback;
        std::string in_env = plat::get_env(d.name);
        auto        it     = file.find(d.name);
        if (it != file.end()) {
            if (d.valid(it->second) || (d.can_be_empty && it->second.empty())) {
                v = it->second;
            } else {
                s.ignored.push_back(std::string(d.name) + "=" + it->second);
            }
        }
        if (!in_env.empty()) {
            if (d.valid(in_env)) {
                v = in_env;
                s.locked.push_back(d.name);
            } else {
                s.ignored.push_back(std::string(d.name) + "=" + in_env + " (environment)");
            }
        }
        s.values[d.name] = v;
    }
    return s;
}

// Writes changed settings into settings.txt, in place of the line that holds each one (commented
// out or not) and at the end otherwise. Everything else in the file is left as it is.
static bool save_settings(const std::map<std::string, std::string> & changes) {
    std::vector<std::string> lines;
    {
        std::istringstream in(read_file("settings.txt"));
        std::string        line;
        while (std::getline(in, line)) {
            if (!line.empty() && line.back() == '\r') {
                line.pop_back();
            }
            lines.push_back(line);
        }
    }
    for (const auto & change : changes) {
        std::string fresh = change.first + "=" + change.second;
        bool        done  = false;
        for (std::string & line : lines) {
            std::string t = trim(line);
            while (!t.empty() && (t[0] == '#' || t[0] == ' ')) {
                t.erase(0, 1);
            }
            std::string name, value;
            if (parse_setting_line(t, name, value) && name == change.first) {
                if (!done) {
                    line = fresh;
                    done = true;
                } else if (trim(line)[0] != '#') {
                    line = "#" + line;  // a second, live line for the same setting would only confuse
                }
            }
        }
        if (!done) {
            lines.push_back(fresh);
        }
    }
    std::string out;
    for (const std::string & line : lines) {
        out += line + "\n";
    }
    if (!write_file("settings.txt.new", out)) {
        return false;
    }
    std::error_code ec;
    fs::rename("settings.txt.new", "settings.txt", ec);
    return !ec;
}

// ------------------------------------------------------------------ what the page shows

struct Download {
    std::string file;
    long long   done  = 0;
    long long   total = 0;
};

struct State {
    std::mutex            mu;
    std::string           phase = "starting";  // stopped | stopping | downloading | starting | running | failed
    std::string           message;
    std::vector<Download> downloads;
    std::string           lan_ip;
    std::string           code;
    Settings              applied;  // the settings the servers were last started with
    bool                  director_up = false;
};

static State             g_state;
static std::atomic<bool> g_want_run{ true };
static std::atomic<bool> g_restart{ false };
static std::atomic<bool> g_quit{ false };

static void set_phase(const std::string & phase, const std::string & message) {
    {
        std::lock_guard<std::mutex> lock(g_state.mu);
        g_state.phase   = phase;
        g_state.message = message;
    }
    if (!message.empty()) {
        say(message);
    }
}

// ------------------------------------------------------------------ start at boot

struct Startup {
    bool        installed = false;  // this folder's companion starts when the PC boots
    bool        elsewhere = false;  // a companion in another folder does
    std::string command;  // what to type to switch it on by hand
    std::string undo;  // and off
};

static std::string capture(const std::string & exe, const std::vector<std::string> & args, int * exit_code = nullptr) {
    static std::mutex           mu;
    std::lock_guard<std::mutex> lock(mu);
    plat::SpawnOptions          opt;
    opt.output   = ".capture.txt";
    opt.truncate = true;
    plat::Child c = plat::spawn(exe, args, opt);
    int         r = c.started() ? c.wait() : 127;
    if (exit_code) {
        *exit_code = r;
    }
    std::string out = read_file(".capture.txt");
    std::error_code ec;
    fs::remove(".capture.txt", ec);
    return out;
}

static Startup startup_status() {
    Startup s;
#ifdef _WIN32
    s.command = "\"" + g_self + "\" --install-startup";
    s.undo    = "\"" + g_self + "\" --remove-startup";
    int         code = 1;
    std::string xml  = capture("schtasks", { "/Query", "/TN", TASK_NAME, "/XML" }, &code);
    if (code == 0) {
        // the task's description is written as UTF-16; compare on the letters alone
        std::string plain;
        for (char ch : xml) {
            if (ch != '\0') {
                plain += ch;
            }
        }
        s.installed = plain.find(g_self) != std::string::npos;
        s.elsewhere = !s.installed;
    }
#else
    s.command = "sudo \"" + g_self + "\" --install-startup";
    s.undo    = "sudo \"" + g_self + "\" --remove-startup";
    if (file_exists(UNIT_PATH)) {
        std::string unit = read_file(UNIT_PATH);
        s.installed      = unit.find("ExecStart=\"" + g_self + "\"") != std::string::npos;
        s.elsewhere      = !s.installed;
    }
#endif
    return s;
}

#ifdef _WIN32
static std::string xml_text(const std::string & s) {
    std::string out;
    for (char c : s) {
        switch (c) {
            case '&': out += "&amp;"; break;
            case '<': out += "&lt;"; break;
            case '>': out += "&gt;"; break;
            case '"': out += "&quot;"; break;
            default: out += c;
        }
    }
    return out;
}
#endif

// Registers this folder's companion to start when the PC boots, before anyone signs in.
// Must be run with administrator (Windows) or root (Linux) rights.
static int install_startup(const std::string & user_arg) {
    if (!plat::is_admin()) {
#ifdef _WIN32
        fprintf(stderr, "This needs an administrator. Open a terminal with \"Run as administrator\" and run:\n  \"%s\" --install-startup\n", g_self.c_str());
#else
        fprintf(stderr, "This needs root. Run:\n  sudo \"%s\" --install-startup\n", g_self.c_str());
#endif
        return 2;
    }
#ifdef _WIN32
    std::string user = user_arg.empty() ? plat::user_name() : user_arg;
    // A task started at boot, run as the person who owns this folder (not as the system), with no
    // stored password: it can use this computer's files and devices and nothing on the network in
    // that person's name. No time limit; started again if it fails.
    std::string xml =
        "<?xml version=\"1.0\" encoding=\"UTF-16\"?>\r\n"
        "<Task version=\"1.2\" xmlns=\"http://schemas.microsoft.com/windows/2004/02/mit/task\">\r\n"
        "  <RegistrationInfo><Description>Starts the VoiceRead PC companion when the PC boots.</Description></RegistrationInfo>\r\n"
        "  <Triggers><BootTrigger><Enabled>true</Enabled><Delay>PT20S</Delay></BootTrigger></Triggers>\r\n"
        "  <Principals><Principal id=\"Author\"><UserId>" + xml_text(user) + "</UserId><LogonType>S4U</LogonType><RunLevel>LeastPrivilege</RunLevel></Principal></Principals>\r\n"
        "  <Settings>\r\n"
        "    <MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy>\r\n"
        "    <DisallowStartIfOnBatteries>false</DisallowStartIfOnBatteries>\r\n"
        "    <StopIfGoingOnBatteries>false</StopIfGoingOnBatteries>\r\n"
        "    <AllowHardTerminate>true</AllowHardTerminate>\r\n"
        "    <StartWhenAvailable>true</StartWhenAvailable>\r\n"
        "    <AllowStartOnDemand>true</AllowStartOnDemand>\r\n"
        "    <Enabled>true</Enabled>\r\n"
        "    <Hidden>false</Hidden>\r\n"
        "    <ExecutionTimeLimit>PT0S</ExecutionTimeLimit>\r\n"
        "    <Priority>7</Priority>\r\n"
        "    <RestartOnFailure><Interval>PT1M</Interval><Count>3</Count></RestartOnFailure>\r\n"
        "  </Settings>\r\n"
        "  <Actions Context=\"Author\"><Exec><Command>" + xml_text(g_self) + "</Command><Arguments>--service</Arguments>"
        "<WorkingDirectory>" + xml_text(g_home) + "</WorkingDirectory></Exec></Actions>\r\n"
        "</Task>\r\n";
    wchar_t temp[MAX_PATH];
    GetTempPathW(MAX_PATH, temp);
    std::wstring path = std::wstring(temp) + L"voiceread-companion-task.xml";
    {
        std::wstring  wide = plat::widen(xml);
        std::ofstream out(fs::path(path), std::ios::binary | std::ios::trunc);
        out.write("\xFF\xFE", 2);
        out.write((const char *) wide.data(), (std::streamsize) (wide.size() * sizeof(wchar_t)));
    }
    int         code = 1;
    std::string said = capture("schtasks", { "/Create", "/TN", TASK_NAME, "/XML", plat::narrow(path), "/F" }, &code);
    DeleteFileW(path.c_str());
    if (code != 0) {
        fprintf(stderr, "Windows did not accept the startup task (%d):\n%s\n", code, said.c_str());
        return 1;
    }
    // At boot nobody is there to answer Windows Firewall's question, so the speech server is let
    // through now, on private and work networks only.
    capture("netsh", { "advfirewall", "firewall", "delete", "rule", std::string("name=") + TASK_NAME });
    capture("netsh", { "advfirewall", "firewall", "add", "rule", std::string("name=") + TASK_NAME, "dir=in", "action=allow",
                       "program=" + g_home + "\\tts-server.exe", "profile=private,domain", "enable=yes" }, &code);
    printf("The companion in %s will start when this PC boots, as %s.\n", g_home.c_str(), user.c_str());
    if (code != 0) {
        printf("Windows Firewall did not take the rule for the speech server; allow tts-server.exe there by hand.\n");
    }
    return 0;
#else
    for (unsigned char c : g_self) {
        if (c < 0x20 || strchr("\"\\%$'`", c)) {
            fprintf(stderr, "This folder's path has a character a startup entry cannot hold safely (quotes, \\, %%, $).\nMove the companion folder and run this again.\n");
            return 1;
        }
    }
    struct passwd * pw = nullptr;
    if (!user_arg.empty()) {
        pw = getpwnam(user_arg.c_str());
    } else {
        for (const char * var : { "SUDO_UID", "PKEXEC_UID" }) {
            std::string uid = plat::get_env(var);
            if (!pw && !uid.empty()) {
                pw = getpwuid((uid_t) atoi(uid.c_str()));
            }
        }
        if (!pw) {
            struct stat st;
            if (stat(g_home.c_str(), &st) == 0) {
                pw = getpwuid(st.st_uid);
            }
        }
    }
    if (!pw || pw->pw_uid == 0) {
        fprintf(stderr, "The companion is started at boot as an ordinary user, never as root.\nSay who:  sudo \"%s\" --install-startup --user NAME\n", g_self.c_str());
        return 1;
    }
    std::string user = pw->pw_name;
    // graphics cards are usually open to these groups; someone signed in at the screen gets them
    // without being a member, a program started at boot does not
    std::string groups;
    for (const char * g : { "render", "video" }) {
        if (getgrnam(g)) {
            groups += std::string(groups.empty() ? "" : " ") + g;
        }
    }
    std::string unit =
        "[Unit]\n"
        "Description=VoiceRead PC companion\n"
        "After=network-online.target\n"
        "Wants=network-online.target\n\n"
        "[Service]\n"
        "Type=simple\n"
        "User=" + user + "\n" +
        (groups.empty() ? "" : "SupplementaryGroups=" + groups + "\n") +
        "WorkingDirectory=" + g_home + "\n"
        "ExecStart=\"" + g_self + "\" --service\n"
        "Restart=on-failure\n"
        "RestartSec=10\n"
        "NoNewPrivileges=true\n\n"
        "[Install]\n"
        "WantedBy=multi-user.target\n";
    if (!write_file(UNIT_PATH, unit)) {
        fprintf(stderr, "Could not write %s\n", UNIT_PATH);
        return 1;
    }
    int reload = plat::spawn("systemctl", { "daemon-reload" }).wait();
    int enable = plat::spawn("systemctl", { "enable", UNIT_NAME }).wait();
    if (reload != 0 || enable != 0) {
        fprintf(stderr, "systemctl did not accept the service (daemon-reload %d, enable %d).\n", reload, enable);
        // leave nothing half-installed behind
        plat::spawn("systemctl", { "disable", UNIT_NAME }).wait();
        std::error_code ec;
        fs::remove(UNIT_PATH, ec);
        return 1;
    }
    printf("The companion in %s will start when this PC boots, as %s.\n", g_home.c_str(), user.c_str());
    return 0;
#endif
}

static int remove_startup() {
    if (!plat::is_admin()) {
#ifdef _WIN32
        fprintf(stderr, "This needs an administrator. Open a terminal with \"Run as administrator\" and run:\n  \"%s\" --remove-startup\n", g_self.c_str());
#else
        fprintf(stderr, "This needs root. Run:\n  sudo \"%s\" --remove-startup\n", g_self.c_str());
#endif
        return 2;
    }
#ifdef _WIN32
    int code = 1;
    capture("schtasks", { "/Delete", "/TN", TASK_NAME, "/F" }, &code);
    capture("netsh", { "advfirewall", "firewall", "delete", "rule", std::string("name=") + TASK_NAME });
    printf(code == 0 ? "The companion no longer starts when this PC boots.\n" : "There was no startup task to remove.\n");
    return 0;
#else
    plat::spawn("systemctl", { "disable", UNIT_NAME }).wait();
    std::error_code ec;
    fs::remove(UNIT_PATH, ec);
    plat::spawn("systemctl", { "daemon-reload" }).wait();
    printf("The companion no longer starts when this PC boots.\n");
    return 0;
#endif
}

// From the control page: asks the system for administrator rights (the system shows its own
// prompt) and runs the install or removal with them. False when no prompt could be shown or the
// request was turned down; the page then shows the command to type instead.
static bool elevate(bool install) {
    if (!plat::has_desktop()) {
        return false;
    }
    std::string action = install ? "--install-startup" : "--remove-startup";
    std::string user   = plat::user_name();
#ifdef _WIN32
    std::wstring     params = plat::widen(action) + (install ? L" --user " + plat::quote_arg(plat::widen(user)) : L"");
    std::wstring     file   = plat::widen(g_self);
    SHELLEXECUTEINFOW info;
    memset(&info, 0, sizeof(info));
    info.cbSize       = sizeof(info);
    info.fMask        = SEE_MASK_NOCLOSEPROCESS | SEE_MASK_NOASYNC;
    info.lpVerb       = L"runas";
    info.lpFile       = file.c_str();
    info.lpParameters = params.c_str();
    info.nShow        = SW_HIDE;
    if (!ShellExecuteExW(&info) || !info.hProcess) {
        return false;
    }
    WaitForSingleObject(info.hProcess, 180000);
    DWORD code = 1;
    GetExitCodeProcess(info.hProcess, &code);
    CloseHandle(info.hProcess);
    return code == 0;
#else
    if (!plat::on_path("pkexec")) {
        return false;
    }
    std::vector<std::string> args = { g_self, action };
    if (install) {
        args.push_back("--user");
        args.push_back(user);
    }
    plat::SpawnOptions opt;
    opt.output = "companion.log";
    plat::Child c = plat::spawn("pkexec", args, opt);
    if (!c.started()) {
        return false;
    }
    for (int i = 0; i < 1800 && c.running(); i++) {
        plat::sleep_ms(100);
    }
    if (c.started()) {
        c.stop();
        return false;
    }
    return c.exit_code == 0;
#endif
}

// ------------------------------------------------------------------ running the servers

static plat::Child g_speech;
static plat::Child g_director;

static bool interrupted() {
    return g_quit || g_restart || !g_want_run;
}

// How large a file on the web is, from the answer to a request for its headers alone. 0 if unknown.
static long long remote_size(const std::string & url) {
    std::string        head = capture("curl", { "-sIL", "--max-time", "25", url });
    std::istringstream in(head);
    std::string        line;
    long long          size = 0;
    while (std::getline(in, line)) {
        std::string low;
        for (char c : line) {
            low += (char) tolower((unsigned char) c);
        }
        if (low.compare(0, 15, "content-length:") == 0) {
            long long n = atoll(trim(low.substr(15)).c_str());
            if (n > 0) {
                size = n;  // the last one is the file itself; earlier ones belong to redirects
            }
        }
    }
    return size;
}

// Fetches the model files that are not here yet. False if a download failed or was interrupted.
static bool fetch_models(const std::vector<std::pair<std::string, std::string>> & wanted) {
    std::vector<std::pair<std::string, std::string>> missing;
    for (const auto & w : wanted) {
        if (file_size("models/" + w.first) <= 0) {
            missing.push_back(w);
        }
    }
    {
        std::lock_guard<std::mutex> lock(g_state.mu);
        g_state.downloads.clear();
        for (const auto & m : missing) {
            Download d;
            d.file = m.first;
            g_state.downloads.push_back(d);
        }
    }
    if (missing.empty()) {
        return true;
    }
    if (!plat::on_path("curl")) {
        set_phase("failed", "curl is needed to download the models. Install it and press Start.");
        return false;
    }
    std::error_code ec;
    fs::create_directories("models", ec);
    for (size_t i = 0; i < missing.size(); i++) {
        const std::string & file = missing[i].first;
        const std::string   url  = missing[i].second + "/" + file;
        const std::string   part = "models/" + file + ".part";
        set_phase("downloading", "Downloading " + file + " (one time)");
        long long total = remote_size(url);
        {
            std::lock_guard<std::mutex> lock(g_state.mu);
            g_state.downloads[i].total = total;
        }
        plat::SpawnOptions opt;
        opt.output = "companion.log";
        plat::Child curl = plat::spawn("curl", { "-L", "--fail", "--retry", "3", "-C", "-", "-sS", "-o", part, url }, opt);
        if (!curl.started()) {
            set_phase("failed", "Could not start curl to download " + file + ".");
            return false;
        }
        while (curl.running()) {
            if (interrupted()) {
                curl.stop();
                return false;
            }
            long long done = file_size(part);
            {
                std::lock_guard<std::mutex> lock(g_state.mu);
                g_state.downloads[i].done = done > 0 ? done : 0;
            }
            plat::sleep_ms(400);
        }
        if (curl.exit_code != 0 || file_size(part) <= 0) {
            set_phase("failed", "Could not download " + file + " (curl said " + std::to_string(curl.exit_code) + "). Check the internet connection and press Start. What is already here is kept.");
            return false;
        }
        fs::rename(fs::u8path(part), fs::u8path("models/" + file), ec);
        std::lock_guard<std::mutex> lock(g_state.mu);
        g_state.downloads[i].done  = file_size("models/" + file);
        g_state.downloads[i].total = g_state.downloads[i].done;
    }
    return true;
}

static void stop_servers() {
    g_speech.stop();
    g_director.stop();
    std::lock_guard<std::mutex> lock(g_state.mu);
    g_state.director_up = false;
}

static bool speech_answers(int port) {
    httplib::Client cli("127.0.0.1", port);
    cli.set_connection_timeout(2);
    cli.set_read_timeout(3);
    auto res = cli.Get("/health");
    return res && res->status == 200;
}

// Downloads what is missing and starts the director and the speech server. False when it could not
// (the reason is in the state) or was interrupted.
static bool start_servers() {
    Settings          s    = load_settings();
    const std::string exe  = plat::exe_suffix();
    const bool        web      = s.on("VOICEREAD_WEB") && file_exists("web/index.html");
    const bool        design   = s.on("VOICEREAD_DESIGN");
    bool              director = s.on("VOICEREAD_DIRECTOR") && file_exists("director/llama-server" + exe);
    for (const std::string & bad : s.ignored) {
        say("Ignored a setting that makes no sense: " + bad);
    }

    const std::string quant        = s.get("VOICEREAD_QUANT");
    const std::string talker       = "qwen-talker-" + s.get("VOICEREAD_MODEL") + "-base-" + quant + ".gguf";
    const std::string design_model = "qwen-talker-1.7b-voicedesign-" + quant + ".gguf";
    const std::string director_model = s.get("VOICEREAD_DIRECTOR_MODEL");
    std::string       speech_url   = plat::get_env("VOICEREAD_MODELS_URL");
    std::string       director_url = plat::get_env("VOICEREAD_DIRECTOR_URL");
    if (speech_url.empty()) {
        speech_url = SPEECH_URL;
    }
    if (director_url.empty()) {
        director_url = DIRECTOR_URL;
    }

    std::vector<std::pair<std::string, std::string>> wanted = { { talker, speech_url }, { CODEC_FILE, speech_url } };
    if (design) {
        wanted.push_back({ design_model, speech_url });
    }
    if (director) {
        if (director_model == DIRECTOR_MODEL) {
            wanted.push_back({ director_model, director_url });
        } else if (file_size("models/" + director_model) <= 0) {
            say("The director is off: models/" + director_model + " is not there.");
            director = false;
        }
    }
    {
        std::lock_guard<std::mutex> lock(g_state.mu);
        g_state.applied = s;
    }
    if (!fetch_models(wanted)) {
        return false;
    }
    if (interrupted()) {
        return false;
    }

    // The pairing code is made once and kept, so a phone needs it typed in only once.
    std::string code;
    if (s.on("VOICEREAD_PAIRING")) {
        code = trim(read_file("pairing-code.txt"));
        if (code.empty()) {
            code = random_text("ABCDEFGHJKMNPQRSTUVWXYZ23456789", 10);
            write_file("pairing-code.txt", code);
#ifndef _WIN32
            chmod("pairing-code.txt", 0600);
#endif
        }
    }
    const int         port   = atoi(s.get("VOICEREAD_PORT").c_str());
    const std::string lan_ip = plat::lan_ip();
    {
        std::lock_guard<std::mutex> lock(g_state.mu);
        g_state.code   = code;
        g_state.lan_ip = lan_ip;
    }

    std::vector<std::string> args = { "--model", "models/" + talker, "--codec", std::string("models/") + CODEC_FILE, "--host", "0.0.0.0", "--port",
                                      std::to_string(port), "--lan-only", "--lang", "auto", "--alias", talker };
    if (!s.get("VOICEREAD_DEVICE").empty()) {
        args.insert(args.end(), { "--device", s.get("VOICEREAD_DEVICE") });
    }
    if (design) {
        args.insert(args.end(), { "--design-model", "models/" + design_model, "--design-device", s.get("VOICEREAD_DESIGN_DEVICE") });
    }
    if (s.on("VOICEREAD_DISCOVERY")) {
        args.push_back("--discovery");
    }
    if (!s.get("VOICEREAD_NAME").empty()) {
        args.insert(args.end(), { "--name", s.get("VOICEREAD_NAME") });
    }
    if (web) {
        args.insert(args.end(), { "--web-root", "web" });
    }
    // book jobs: whole books a phone hands over to be made while it is away, kept in "jobs" here
    args.insert(args.end(), { "--jobs-dir", "jobs" });

    plat::SpawnOptions speech_opt;
    speech_opt.output            = "server.log";
    speech_opt.env["TTS_API_KEY"] = code;  // empty: no pairing code is asked for
    speech_opt.env["TTS_DIRECTOR_KEY"] = "";
#ifndef _WIN32
    speech_opt.env["LD_LIBRARY_PATH"] = g_home;
#endif

    if (director) {
        // The director is a second program that only this computer can reach, with a key made for
        // this run that only the speech server is told.
        const std::string        key   = random_text("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789", 32);
        std::vector<std::string> dargs = { "-m", "models/" + director_model, "--host", "127.0.0.1", "--port", std::to_string(port + 1), "-c", "8192", "-np", "1",
                                           "--reasoning", "off", "--no-ui", "--offline", "--sleep-idle-seconds", "300", "--log-file", "director.log" };
        if (s.get("VOICEREAD_DIRECTOR_DEVICE") == "CPU") {
            dargs.insert(dargs.end(), { "--device", "none" });
        }
        plat::SpawnOptions dopt;
        dopt.env["LLAMA_API_KEY"] = key;
#ifndef _WIN32
        // its own libraries only: the speech server's are a different version of the same names
        dopt.env["LD_LIBRARY_PATH"] = g_home + "/director";
#endif
        rotate("director.log");
        g_director = plat::spawn(g_home + "/director/llama-server" + exe, dargs, dopt);
        if (g_director.started()) {
            speech_opt.env["TTS_DIRECTOR_KEY"] = key;
            args.insert(args.end(), { "--director-port", std::to_string(port + 1) });
        } else {
            say("The director could not be started; carrying on without it.");
            director = false;
        }
    }
    {
        std::lock_guard<std::mutex> lock(g_state.mu);
        g_state.director_up = director;
    }

    rotate("server.log");
    set_phase("starting", "Starting the speech server (loading the voice model)");
    g_speech = plat::spawn(g_home + "/tts-server" + exe, args, speech_opt);
    if (!g_speech.started()) {
        stop_servers();
        set_phase("failed", "The speech server (tts-server) could not be started. Is the companion folder complete?");
        return false;
    }
    for (int i = 0; i < 2 * 60 * 20; i++) {  // large models on a slow disk take minutes
        if (interrupted()) {
            return false;
        }
        if (!g_speech.running()) {
            stop_servers();
            set_phase("failed", "The speech server stopped while starting (code " + std::to_string(g_speech.exit_code) +
                                    "). The log below says why; a port already in use and a model that does not fit in memory are the usual reasons.");
            return false;
        }
        if (speech_answers(port)) {
            break;
        }
        plat::sleep_ms(500);
    }

    const std::string shown = lan_ip.empty() ? "<this computer's address>" : lan_ip;
    std::string       banner = "\n  VoiceRead PC companion\n  ----------------------\n  In the phone app: Models -> PC companion\n      Address       " + shown + ":" +
                               std::to_string(port) + "\n      Pairing code  " + (code.empty() ? "off (any device on this network can use this PC)" : code) + "\n";
    if (web) {
        banner += "\n  In a browser on this network:  http://" + shown + ":" + std::to_string(port) + (code.empty() ? "" : "   (asks for the same pairing code)") +
                  "\n  In a browser on this computer: http://localhost:" + std::to_string(port) + "\n";
    }
    banner += std::string("\n  Describe a voice: ") + (design ? "on" : "off") + "    Director (who is speaking): " + (director ? "on" : "off") +
              "\n  Found by phones searching this network: " + (s.on("VOICEREAD_DISCOVERY") ? "yes" : "no") +
              "\n  Only devices on your local network are answered.\n\n  Control page, on this computer only: http://127.0.0.1:" + s.get("VOICEREAD_PANEL_PORT") + "\n";
    {
        std::lock_guard<std::mutex> lock(g_state.mu);
        g_state.phase   = "running";
        g_state.message = "";
    }
    say(banner);
    return true;
}

// Keeps the servers in the state that is wanted: running, stopped, or started afresh.
static void runner() {
    int  crashes = 0;
    auto since   = std::chrono::steady_clock::now();
    bool held    = false;  // something went wrong; wait to be told to try again
    while (!g_quit) {
        if (g_restart.exchange(false)) {
            stop_servers();
            held    = false;
            crashes = 0;
        }
        if (!g_want_run) {
            if (g_speech.started() || g_director.started()) {
                stop_servers();
            }
            {
                std::lock_guard<std::mutex> lock(g_state.mu);
                if (g_state.phase != "stopped") {
                    g_state.phase   = "stopped";
                    g_state.message = "";
                }
            }
            held = false;
            plat::sleep_ms(200);
            continue;
        }
        if (!g_speech.started()) {
            if (!held && !start_servers() && !interrupted()) {
                held = true;
            }
            plat::sleep_ms(200);
            continue;
        }
        if (!g_speech.running()) {
            auto now = std::chrono::steady_clock::now();
            if (now - since > std::chrono::minutes(10)) {
                crashes = 0;
                since   = now;
            }
            crashes++;
            stop_servers();
            if (crashes > 3) {
                set_phase("failed", "The speech server keeps stopping (code " + std::to_string(g_speech.exit_code) + "). The log below says why. Press Start to try again.");
                held = true;
            } else {
                say("The speech server stopped (code " + std::to_string(g_speech.exit_code) + "). Starting it again.");
            }
            continue;
        }
        if (g_director.started() && !g_director.running()) {
            say("The director stopped (code " + std::to_string(g_director.exit_code) + "). Restart the companion to bring it back.");
            std::lock_guard<std::mutex> lock(g_state.mu);
            g_state.director_up = false;
        }
        plat::sleep_ms(400);
    }
    stop_servers();
}

// ------------------------------------------------------------------ the control page

static std::mutex g_startup_mu;
static Startup    g_startup;

static void refresh_startup() {
    Startup                     fresh = startup_status();
    std::lock_guard<std::mutex> lock(g_startup_mu);
    g_startup = fresh;
}

static std::string state_json() {
    Settings    now = load_settings();
    Startup     startup;
    {
        std::lock_guard<std::mutex> lock(g_startup_mu);
        startup = g_startup;
    }
    std::lock_guard<std::mutex> lock(g_state.mu);
    const Settings &            a       = g_state.applied;
    const bool                  live    = g_state.phase == "running";
    bool                        pending = false;
    std::string                 out     = "{";
    out += "\"app\":" + json_string(APP_ID);
    out += ",\"os\":" + json_string(
#ifdef _WIN32
                            "windows"
#else
                            "linux"
#endif
                        );
    out += ",\"mode\":" + json_string(g_mode);
    out += ",\"folder\":" + json_string(g_home);
    out += ",\"phase\":" + json_string(g_state.phase);
    out += ",\"message\":" + json_string(g_state.message);
    out += ",\"lanIp\":" + json_string(g_state.lan_ip);
    out += ",\"port\":" + std::to_string(atoi((live ? a : now).get("VOICEREAD_PORT").c_str()));
    out += ",\"code\":" + json_string(live ? g_state.code : "");
    out += ",\"pairing\":" + std::string((live ? a : now).on("VOICEREAD_PAIRING") ? "true" : "false");
    out += ",\"directorUp\":" + std::string(g_state.director_up ? "true" : "false");
    out += ",\"hasDirector\":" + std::string(file_exists(std::string("director/llama-server") + plat::exe_suffix()) ? "true" : "false");
    out += ",\"hasWeb\":" + std::string(file_exists("web/index.html") ? "true" : "false");
    out += ",\"settings\":{";
    bool first = true;
    for (const SettingDef & d : SETTINGS) {
        out += std::string(first ? "" : ",") + json_string(d.name) + ":" + json_string(now.get(d.name));
        first = false;
        if (live && a.get(d.name) != now.get(d.name)) {
            pending = true;
        }
    }
    out += "},\"locked\":[";
    for (size_t i = 0; i < now.locked.size(); i++) {
        out += std::string(i ? "," : "") + json_string(now.locked[i]);
    }
    out += "],\"pending\":" + std::string(pending ? "true" : "false");
    out += ",\"downloads\":[";
    for (size_t i = 0; i < g_state.downloads.size(); i++) {
        const Download & d = g_state.downloads[i];
        out += std::string(i ? "," : "") + "{\"file\":" + json_string(d.file) + ",\"done\":" + std::to_string(d.done) + ",\"total\":" + std::to_string(d.total) + "}";
    }
    out += "],\"startup\":{\"installed\":" + std::string(startup.installed ? "true" : "false") + ",\"elsewhere\":" + (startup.elsewhere ? "true" : "false") +
           ",\"command\":" + json_string(startup.command) + ",\"undo\":" + json_string(startup.undo) + "}";
    return out + "}";
}

static std::string lower(const std::string & s) {
    std::string out;
    for (char c : s) {
        out += (char) tolower((unsigned char) c);
    }
    return out;
}

// The page can show the pairing code, switch it off, and stop or reconfigure the companion, so it
// is answered only on this computer, and only to a browser that is showing the page itself:
//  - the request must be for 127.0.0.1 or localhost by name (a site that points its own domain at
//    this computer arrives with that domain instead);
//  - a browser's Origin, when it sends one, must be this page;
//  - anything that changes something must carry a header that a page from another site cannot add.
static bool guard(const httplib::Request & req, httplib::Response & res, int port) {
    const std::string host  = lower(req.get_header_value("Host"));
    const std::string port_s = std::to_string(port);
    const bool        local_name = host == "127.0.0.1:" + port_s || host == "localhost:" + port_s;
    bool              ok         = local_name && (req.remote_addr == "127.0.0.1" || req.remote_addr == "::1");
    if (ok && req.has_header("Origin")) {
        ok = lower(req.get_header_value("Origin")) == "http://" + host;
    }
    if (ok && req.method != "GET" && req.method != "HEAD") {
        ok = req.get_header_value("X-VoiceRead-Panel") == "1";
    }
    if (ok && req.has_header("Sec-Fetch-Site")) {
        const std::string site = req.get_header_value("Sec-Fetch-Site");
        // "none" is someone typing the address or using the shortcut; "same-origin" is the page itself
        ok = site == "same-origin" || (site == "none" && req.method == "GET");
    }
    if (!ok) {
        res.status = 403;
        res.set_content("{\"error\":\"the control page is for this computer only\"}", "application/json");
    }
    return ok;
}

static int run_panel(httplib::Server & panel, int port) {
    const httplib::Headers page_headers = {
        { "Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self' data:; base-uri 'none'; "
                                     "form-action 'none'; frame-ancestors 'none'" },
        { "X-Content-Type-Options", "nosniff" },
        { "Referrer-Policy", "no-referrer" },
        { "Cross-Origin-Resource-Policy", "same-origin" },
        { "Cache-Control", "no-store" },
    };
    panel.set_pre_routing_handler([port](const httplib::Request & req, httplib::Response & res) {
        return guard(req, res, port) ? httplib::Server::HandlerResponse::Unhandled : httplib::Server::HandlerResponse::Handled;
    });
    panel.set_default_headers({ { "Cache-Control", "no-store" }, { "X-Content-Type-Options", "nosniff" } });
    panel.set_payload_max_length(64 * 1024);
    panel.set_mount_point("/", "panel", page_headers);

    auto send_state = [](httplib::Response & res) { res.set_content(state_json(), "application/json"); };

    panel.Get("/api/state", [send_state](const httplib::Request &, httplib::Response & res) { send_state(res); });

    panel.Get("/api/log", [](const httplib::Request & req, httplib::Response & res) {
        const std::string name = req.get_param_value("name");
        const char *      file = name == "server" ? "server.log" : name == "director" ? "director.log" : "companion.log";
        res.set_content(tail_of(file, 24 * 1024), "text/plain; charset=utf-8");
    });

    panel.Post("/api/settings", [send_state](const httplib::Request & req, httplib::Response & res) {
        std::map<std::string, std::string> changes;
        std::string                        problem;
        yyjson_doc *                       doc  = yyjson_read(req.body.data(), req.body.size(), 0);
        yyjson_val *                       root = doc ? yyjson_doc_get_root(doc) : nullptr;
        if (!root || !yyjson_is_obj(root)) {
            problem = "not a settings object";
        } else {
            yyjson_obj_iter it = yyjson_obj_iter_with(root);
            yyjson_val *    key;
            while ((key = yyjson_obj_iter_next(&it))) {
                yyjson_val *       val  = yyjson_obj_iter_get_val(key);
                const std::string  name = yyjson_get_str(key) ? yyjson_get_str(key) : "";
                const SettingDef * def  = setting_def(name);
                if (!def || !yyjson_is_str(val)) {
                    problem = "unknown setting: " + name;
                    break;
                }
                const std::string value = trim(yyjson_get_str(val));
                if (!(def->valid(value) || (def->can_be_empty && value.empty()))) {
                    problem = "not a value " + name + " can take";
                    break;
                }
                changes[name] = value;
            }
        }
        if (doc) {
            yyjson_doc_free(doc);
        }
        if (problem.empty() && !changes.empty() && !save_settings(changes)) {
            problem = "settings.txt could not be written";
        }
        if (!problem.empty()) {
            res.status = 400;
            res.set_content("{\"error\":" + json_string(problem) + "}", "application/json");
            return;
        }
        for (const auto & c : changes) {
            say("Setting changed on the control page: " + c.first + "=" + c.second);
        }
        send_state(res);
    });

    // the page is told at once that something is happening; the runner does the work
    auto begin = [](bool run) {
        {
            std::lock_guard<std::mutex> lock(g_state.mu);
            g_state.phase   = run ? "starting" : "stopping";
            g_state.message = "";
        }
        g_want_run = run;
        if (run) {
            g_restart = true;
        }
    };
    panel.Post("/api/start", [send_state, begin](const httplib::Request &, httplib::Response & res) {
        begin(true);
        send_state(res);
    });
    panel.Post("/api/restart", [send_state, begin](const httplib::Request &, httplib::Response & res) {
        begin(true);
        send_state(res);
    });
    panel.Post("/api/stop", [send_state, begin](const httplib::Request &, httplib::Response & res) {
        begin(false);
        send_state(res);
    });
    panel.Post("/api/quit", [](const httplib::Request &, httplib::Response & res) {
        res.set_content("{\"ok\":true}", "application/json");
        g_quit = true;
    });
    panel.Post("/api/new-code", [send_state, begin](const httplib::Request &, httplib::Response & res) {
        std::error_code ec;
        fs::remove("pairing-code.txt", ec);
        say("A new pairing code was asked for on the control page.");
        begin(true);
        send_state(res);
    });
    panel.Post("/api/startup", [](const httplib::Request & req, httplib::Response & res) {
        const bool install = req.body.find("\"on\":true") != std::string::npos;
        const bool ok      = elevate(install);
        refresh_startup();
        Startup now;
        {
            std::lock_guard<std::mutex> lock(g_startup_mu);
            now = g_startup;
        }
        const bool done = ok && now.installed == install;
        say(std::string("Start when the PC boots: ") + (install ? "switching on" : "switching off") + (done ? " done." : " was not done from the page."));
        res.set_content(std::string("{\"ok\":") + (done ? "true" : "false") + ",\"state\":" + state_json() + "}", "application/json");
    });

    if (!panel.bind_to_port("127.0.0.1", port)) {
        return 1;
    }
    std::thread([&panel] { panel.listen_after_bind(); }).detach();
    return 0;
}

// ------------------------------------------------------------------ talking to a running companion

static bool running_already(int port, std::string * state = nullptr) {
    httplib::Client cli("127.0.0.1", port);
    cli.set_connection_timeout(1);
    cli.set_read_timeout(3);
    auto res = cli.Get("/api/state");
    if (!res || res->status != 200 || res->body.find(std::string("\"app\":\"") + APP_ID + "\"") == std::string::npos) {
        return false;
    }
    if (state) {
        *state = res->body;
    }
    return true;
}

#ifndef _WIN32
// Puts the companion in the desktop's list of applications, so it can be opened like any other.
static void add_to_app_menu() {
    std::string home = plat::get_env("HOME");
    if (home.empty() || g_self.find_first_of("\"\\`$\n") != std::string::npos) {
        return;
    }
    std::string     dir = home + "/.local/share/applications";
    std::error_code ec;
    fs::create_directories(dir, ec);
    std::string entry = "[Desktop Entry]\nType=Application\nName=VoiceRead Companion\nComment=Speech for the VoiceRead app, made on this computer\n"
                        "Exec=\"" + g_self + "\" --open\nIcon=" + g_home + "/panel/icon.svg\nTerminal=false\nCategories=AudioVideo;Audio;\n";
    if (read_file(dir + "/voiceread-companion.desktop") != entry) {
        write_file(dir + "/voiceread-companion.desktop", entry);
    }
}
#endif

static void on_signal(int) {
    g_quit = true;
}

#ifdef _WIN32
static BOOL WINAPI on_console(DWORD) {
    g_quit = true;
    plat::sleep_ms(4000);  // give the servers time to be stopped before Windows ends this program
    return TRUE;
}
#endif

int main(int argc, char ** argv) {
#ifdef _WIN32
    WSADATA wsa;
    WSAStartup(MAKEWORD(2, 2), &wsa);
    SetConsoleOutputCP(CP_UTF8);
#endif
    g_self = plat::self_path();
    g_home = plat::dir_of(g_self);
    if (g_self.empty() || !plat::change_dir(g_home)) {
        fprintf(stderr, "Could not find this program's own folder.\n");
        return 1;
    }

    std::string action, user;
    for (int i = 1; i < argc; i++) {
        std::string a = argv[i];
        if (a == "--user" && i + 1 < argc) {
            user = argv[++i];
        } else if (a == "--help" || a == "-h") {
            printf("VoiceRead PC companion\n\n"
                   "  (no option)         run here, in this window, until Ctrl+C\n"
                   "  --open              open the control page; start the companion in the background if it is not running\n"
                   "  --service           run with no window\n"
                   "  --install-startup   start when this PC boots (needs administrator / root)\n"
                   "  --remove-startup    stop starting when this PC boots (needs administrator / root)\n"
                   "  --stop              end a running companion\n\n"
                   "Settings are in settings.txt in this folder, and on the control page.\n");
            return 0;
        } else {
            action = a;
        }
    }
    if (action == "--install-startup") {
        return install_startup(user);
    }
    if (action == "--remove-startup") {
        return remove_startup();
    }

    const int         panel_port = atoi(load_settings().get("VOICEREAD_PANEL_PORT").c_str());
    const std::string panel_url  = "http://127.0.0.1:" + std::to_string(panel_port) + "/";

    if (action == "--stop") {
        httplib::Client cli("127.0.0.1", panel_port);
        auto            res = cli.Post("/api/quit", httplib::Headers{ { "X-VoiceRead-Panel", "1" } }, "", "application/json");
        printf(res && res->status == 200 ? "The companion is ending.\n" : "No companion is running here.\n");
        return 0;
    }
    if (action == "--open") {
#ifndef _WIN32
        add_to_app_menu();
#endif
        if (!running_already(panel_port)) {
            plat::SpawnOptions detached;
            detached.detached = true;
            plat::spawn(g_self, { "--background" }, detached);
            for (int i = 0; i < 100 && !running_already(panel_port); i++) {
                plat::sleep_ms(150);
            }
        }
        if (!running_already(panel_port)) {
            fprintf(stderr, "The companion did not start. See companion.log in %s\n", g_home.c_str());
            return 1;
        }
        plat::open_window(panel_url);
        return 0;
    }
    if (action == "--background") {
        g_mode = "background";
    } else if (action == "--service") {
        g_mode = "service";
    } else if (!action.empty()) {
        fprintf(stderr, "Unknown option %s (try --help)\n", action.c_str());
        return 2;
    }

    if (running_already(panel_port)) {
        fprintf(stderr, "The companion in this folder is already running. Its control page: %s\n", panel_url.c_str());
        return 3;
    }
    rotate("companion.log");
    httplib::Server panel;
    if (run_panel(panel, panel_port) != 0) {
        say("Port " + std::to_string(panel_port) + " on this computer is taken, so the control page cannot be shown. Set VOICEREAD_PANEL_PORT in settings.txt to another.");
        return 1;
    }
#ifdef _WIN32
    SetConsoleCtrlHandler(on_console, TRUE);
#else
    signal(SIGINT, on_signal);
    signal(SIGTERM, on_signal);
    signal(SIGHUP, on_signal);
    signal(SIGPIPE, SIG_IGN);
#endif
    signal(SIGINT, on_signal);
    signal(SIGTERM, on_signal);

    say(std::string("VoiceRead PC companion started (") + g_mode + ") in " + g_home);
    say("Control page, on this computer only: " + panel_url);
    refresh_startup();
    std::thread work(runner);
    int         ticks = 0;
    while (!g_quit) {
        plat::sleep_ms(200);
        if (++ticks % 300 == 0) {
            refresh_startup();  // someone may have switched it on or off from a terminal
        }
    }
    say("Stopping.");
    work.join();
    panel.stop();
    return 0;
}
