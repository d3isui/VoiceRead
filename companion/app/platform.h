// VoiceRead PC companion: the few things that differ between Windows and Linux.
// Starting and stopping other programs, finding this program's folder, opening a browser window.
#pragma once

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <map>
#include <string>
#include <vector>

#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <shellapi.h>
#define SECURITY_WIN32
#include <security.h>
#else
#include <arpa/inet.h>
#include <fcntl.h>
#include <grp.h>
#include <netinet/in.h>
#include <pwd.h>
#include <signal.h>
#include <sys/prctl.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <unistd.h>
#endif

namespace plat {

#ifdef _WIN32
inline std::wstring widen(const std::string & s) {
    if (s.empty()) {
        return L"";
    }
    int n = MultiByteToWideChar(CP_UTF8, 0, s.data(), (int) s.size(), nullptr, 0);
    std::wstring w(n, L'\0');
    MultiByteToWideChar(CP_UTF8, 0, s.data(), (int) s.size(), &w[0], n);
    return w;
}
inline std::string narrow(const std::wstring & w) {
    if (w.empty()) {
        return "";
    }
    int n = WideCharToMultiByte(CP_UTF8, 0, w.data(), (int) w.size(), nullptr, 0, nullptr, nullptr);
    std::string s(n, '\0');
    WideCharToMultiByte(CP_UTF8, 0, w.data(), (int) w.size(), &s[0], n, nullptr, nullptr);
    return s;
}
// One argument, quoted the way programs on Windows expect to un-quote it.
inline std::wstring quote_arg(const std::wstring & a) {
    if (!a.empty() && a.find_first_of(L" \t\n\v\"") == std::wstring::npos) {
        return a;
    }
    std::wstring out = L"\"";
    for (size_t i = 0;; i++) {
        size_t slashes = 0;
        while (i < a.size() && a[i] == L'\\') {
            i++;
            slashes++;
        }
        if (i == a.size()) {
            out.append(slashes * 2, L'\\');
            break;
        }
        if (a[i] == L'"') {
            out.append(slashes * 2 + 1, L'\\');
        } else {
            out.append(slashes, L'\\');
        }
        out.push_back(a[i]);
    }
    out.push_back(L'"');
    return out;
}
#endif

inline const char * exe_suffix() {
#ifdef _WIN32
    return ".exe";
#else
    return "";
#endif
}

// The full path of this program.
inline std::string self_path() {
#ifdef _WIN32
    wchar_t buf[32768];
    DWORD n = GetModuleFileNameW(nullptr, buf, 32768);
    return narrow(std::wstring(buf, n));
#else
    char buf[4096];
    ssize_t n = readlink("/proc/self/exe", buf, sizeof(buf) - 1);
    return n > 0 ? std::string(buf, (size_t) n) : "";
#endif
}

inline std::string dir_of(const std::string & path) {
    size_t at = path.find_last_of("/\\");
    return at == std::string::npos ? "." : path.substr(0, at);
}

inline bool change_dir(const std::string & dir) {
#ifdef _WIN32
    return SetCurrentDirectoryW(widen(dir).c_str()) != 0;
#else
    return chdir(dir.c_str()) == 0;
#endif
}

inline void sleep_ms(int ms) {
#ifdef _WIN32
    Sleep((DWORD) ms);
#else
    usleep((useconds_t) ms * 1000);
#endif
}

inline std::string get_env(const std::string & name) {
#ifdef _WIN32
    wchar_t buf[32768];
    DWORD n = GetEnvironmentVariableW(widen(name).c_str(), buf, 32768);
    return n > 0 && n < 32768 ? narrow(std::wstring(buf, n)) : "";
#else
    const char * v = getenv(name.c_str());
    return v ? v : "";
#endif
}

// Sets (or, with an empty value, removes) a variable in this program's own environment.
inline void set_env(const std::string & name, const std::string & value) {
#ifdef _WIN32
    SetEnvironmentVariableW(widen(name).c_str(), value.empty() ? nullptr : widen(value).c_str());
#else
    if (value.empty()) {
        unsetenv(name.c_str());
    } else {
        setenv(name.c_str(), value.c_str(), 1);
    }
#endif
}

// ------------------------------------------------------------------ other programs

#ifdef _WIN32
// Programs started by this one are put in a "job" that Windows ends when this program ends,
// however it ends, so no speech server is ever left behind holding the port.
inline HANDLE job() {
    static HANDLE h = [] {
        HANDLE j = CreateJobObjectW(nullptr, nullptr);
        if (j) {
            JOBOBJECT_EXTENDED_LIMIT_INFORMATION info;
            memset(&info, 0, sizeof(info));
            info.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
            SetInformationJobObject(j, JobObjectExtendedLimitInformation, &info, sizeof(info));
        }
        return j;
    }();
    return h;
}
#endif

struct Child {
#ifdef _WIN32
    HANDLE handle = nullptr;
#else
    pid_t pid = -1;
#endif
    int exit_code = -1;  // valid once running() has returned false

    bool started() const {
#ifdef _WIN32
        return handle != nullptr;
#else
        return pid > 0;
#endif
    }

    bool running() {
        if (!started()) {
            return false;
        }
#ifdef _WIN32
        if (WaitForSingleObject(handle, 0) == WAIT_TIMEOUT) {
            return true;
        }
        DWORD code = 0;
        GetExitCodeProcess(handle, &code);
        exit_code = (int) code;
        CloseHandle(handle);
        handle = nullptr;
        return false;
#else
        int status = 0;
        pid_t r = waitpid(pid, &status, WNOHANG);
        if (r == 0) {
            return true;
        }
        exit_code = WIFEXITED(status) ? WEXITSTATUS(status) : 128 + (WIFSIGNALED(status) ? WTERMSIG(status) : 0);
        pid = -1;
        return false;
#endif
    }

    // Asks the program to end, and ends it if it has not gone within a few seconds.
    void stop() {
        if (!running()) {
            return;
        }
#ifdef _WIN32
        TerminateProcess(handle, 1);
        WaitForSingleObject(handle, 5000);
#else
        kill(pid, SIGTERM);
        for (int i = 0; i < 50 && running(); i++) {
            sleep_ms(100);
        }
        if (started()) {
            kill(pid, SIGKILL);
            for (int i = 0; i < 20 && running(); i++) {
                sleep_ms(100);
            }
        }
#endif
        running();
    }

    int wait() {
        while (running()) {
            sleep_ms(50);
        }
        return exit_code;
    }
};

struct SpawnOptions {
    std::map<std::string, std::string> env;  // added to (or, when empty, removed from) the program's environment
    std::string                        output;  // file that receives what the program prints; empty = nowhere
    bool                               truncate = false;  // start that file afresh instead of adding to it
    bool                               detached = false;  // outlives this program (a browser window, a background copy)
};

// Starts a program. `exe` is a full path, or a bare name to be found on the PATH.
inline Child spawn(const std::string & exe, const std::vector<std::string> & args, const SpawnOptions & opt = SpawnOptions()) {
    Child c;
#ifdef _WIN32
    std::wstring cmd = quote_arg(widen(exe));
    for (const std::string & a : args) {
        cmd += L" " + quote_arg(widen(a));
    }
    std::map<std::string, std::string> before;
    for (const auto & kv : opt.env) {
        before[kv.first] = get_env(kv.first);
        set_env(kv.first, kv.second);
    }
    SECURITY_ATTRIBUTES sa;
    sa.nLength              = sizeof(sa);
    sa.lpSecurityDescriptor = nullptr;
    sa.bInheritHandle       = TRUE;
    HANDLE out              = INVALID_HANDLE_VALUE;
    if (!opt.output.empty()) {
        out = CreateFileW(widen(opt.output).c_str(), opt.truncate ? GENERIC_WRITE : FILE_APPEND_DATA, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, &sa,
                          opt.truncate ? CREATE_ALWAYS : OPEN_ALWAYS, FILE_ATTRIBUTE_NORMAL, nullptr);
    }
    if (out == INVALID_HANDLE_VALUE) {
        out = CreateFileW(L"NUL", GENERIC_WRITE, FILE_SHARE_READ | FILE_SHARE_WRITE, &sa, OPEN_EXISTING, 0, nullptr);
    }
    HANDLE       in = CreateFileW(L"NUL", GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE, &sa, OPEN_EXISTING, 0, nullptr);
    STARTUPINFOW si;
    memset(&si, 0, sizeof(si));
    si.cb         = sizeof(si);
    si.dwFlags    = STARTF_USESTDHANDLES;
    si.hStdInput  = in;
    si.hStdOutput = out;
    si.hStdError  = out;
    PROCESS_INFORMATION pi;
    memset(&pi, 0, sizeof(pi));
    DWORD flags = CREATE_NO_WINDOW | (opt.detached ? (CREATE_NEW_PROCESS_GROUP | CREATE_BREAKAWAY_FROM_JOB) : CREATE_SUSPENDED);
    std::vector<wchar_t> line(cmd.begin(), cmd.end());
    line.push_back(L'\0');
    BOOL ok = CreateProcessW(nullptr, line.data(), nullptr, nullptr, TRUE, flags, nullptr, nullptr, &si, &pi);
    if (!ok && opt.detached) {
        // this program is not in a job that allows breaking away: start it plainly
        ok = CreateProcessW(nullptr, line.data(), nullptr, nullptr, TRUE, CREATE_NO_WINDOW | CREATE_NEW_PROCESS_GROUP, nullptr, nullptr, &si, &pi);
    }
    for (const auto & kv : before) {
        set_env(kv.first, kv.second);
    }
    if (in != INVALID_HANDLE_VALUE) {
        CloseHandle(in);
    }
    if (out != INVALID_HANDLE_VALUE) {
        CloseHandle(out);
    }
    if (!ok) {
        return c;
    }
    if (!opt.detached) {
        if (job()) {
            AssignProcessToJobObject(job(), pi.hProcess);
        }
        ResumeThread(pi.hThread);
    }
    CloseHandle(pi.hThread);
    c.handle = pi.hProcess;
#else
    std::vector<char *> argv;
    argv.push_back(const_cast<char *>(exe.c_str()));
    for (const std::string & a : args) {
        argv.push_back(const_cast<char *>(a.c_str()));
    }
    argv.push_back(nullptr);
    pid_t parent = getpid();
    pid_t pid    = fork();
    if (pid < 0) {
        return c;
    }
    if (pid == 0) {
        if (opt.detached) {
            setsid();
        } else {
            // end with the companion, however it ends
            prctl(PR_SET_PDEATHSIG, SIGTERM);
            if (getppid() != parent) {
                _exit(127);
            }
        }
        for (const auto & kv : opt.env) {
            if (kv.second.empty()) {
                unsetenv(kv.first.c_str());
            } else {
                setenv(kv.first.c_str(), kv.second.c_str(), 1);
            }
        }
        int in  = open("/dev/null", O_RDONLY);
        int out = opt.output.empty() ? open("/dev/null", O_WRONLY)
                                     : open(opt.output.c_str(), O_WRONLY | O_CREAT | (opt.truncate ? O_TRUNC : O_APPEND), 0644);
        if (out < 0) {
            out = open("/dev/null", O_WRONLY);
        }
        dup2(in, 0);
        dup2(out, 1);
        dup2(out, 2);
        for (int fd = 3; fd < 1024; fd++) {
            close(fd);
        }
        signal(SIGINT, SIG_DFL);
        signal(SIGTERM, SIG_DFL);
        if (exe.find('/') != std::string::npos) {
            execv(exe.c_str(), argv.data());
        } else {
            execvp(exe.c_str(), argv.data());
        }
        _exit(127);
    }
    c.pid = pid;
#endif
    return c;
}

// True when a program of this name can be found on the PATH.
inline bool on_path(const std::string & name) {
#ifdef _WIN32
    wchar_t buf[MAX_PATH];
    return SearchPathW(nullptr, widen(name).c_str(), L".exe", MAX_PATH, buf, nullptr) > 0;
#else
    std::string path = get_env("PATH");
    size_t      at   = 0;
    while (at <= path.size()) {
        size_t      end = path.find(':', at);
        std::string dir = path.substr(at, end == std::string::npos ? std::string::npos : end - at);
        if (!dir.empty() && access((dir + "/" + name).c_str(), X_OK) == 0) {
            return true;
        }
        if (end == std::string::npos) {
            break;
        }
        at = end + 1;
    }
    return false;
#endif
}

// The address other devices on the network use for this computer, found by asking the system
// which of its addresses it would use to reach the wider network. Nothing is sent.
inline std::string lan_ip() {
    std::string ip;
#ifdef _WIN32
    WSADATA wsa;
    WSAStartup(MAKEWORD(2, 2), &wsa);
    SOCKET s = socket(AF_INET, SOCK_DGRAM, 0);
    if (s == INVALID_SOCKET) {
        return ip;
    }
#else
    int s = socket(AF_INET, SOCK_DGRAM, 0);
    if (s < 0) {
        return ip;
    }
#endif
    sockaddr_in to;
    memset(&to, 0, sizeof(to));
    to.sin_family = AF_INET;
    to.sin_port   = htons(9);
    inet_pton(AF_INET, "192.0.2.1", &to.sin_addr);
    if (connect(s, (sockaddr *) &to, sizeof(to)) == 0) {
        sockaddr_in me;
        memset(&me, 0, sizeof(me));
#ifdef _WIN32
        int len = sizeof(me);
#else
        socklen_t len = sizeof(me);
#endif
        if (getsockname(s, (sockaddr *) &me, &len) == 0) {
            char buf[64] = { 0 };
            inet_ntop(AF_INET, &me.sin_addr, buf, sizeof(buf));
            ip = buf;
        }
    }
#ifdef _WIN32
    closesocket(s);
#else
    close(s);
#endif
    return ip == "0.0.0.0" ? "" : ip;
}

// Who is running this program, in the form the system's own tools take.
inline std::string user_name() {
#ifdef _WIN32
    wchar_t buf[512];
    ULONG   n = 512;
    if (GetUserNameExW(NameSamCompatible, buf, &n)) {
        return narrow(std::wstring(buf, n));
    }
    return get_env("USERNAME");
#else
    struct passwd * pw = getpwuid(geteuid());
    return pw ? pw->pw_name : "";
#endif
}

// True when this program has administrator (Windows) or root (Linux) rights.
inline bool is_admin() {
#ifdef _WIN32
    HANDLE token = nullptr;
    if (!OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &token)) {
        return false;
    }
    TOKEN_ELEVATION e;
    DWORD           n  = 0;
    BOOL            ok = GetTokenInformation(token, TokenElevation, &e, sizeof(e), &n);
    CloseHandle(token);
    return ok && e.TokenIsElevated;
#else
    return geteuid() == 0;
#endif
}

// True when someone is sitting at a desktop this program can show a window or a prompt on.
inline bool has_desktop() {
#ifdef _WIN32
    DWORD session = 0;
    return ProcessIdToSessionId(GetCurrentProcessId(), &session) && session != 0;
#else
    return !get_env("DISPLAY").empty() || !get_env("WAYLAND_DISPLAY").empty();
#endif
}

// Opens a page in a window of its own where a browser that can do that is installed, and in the
// usual browser otherwise.
inline void open_window(const std::string & url) {
    SpawnOptions detached;
    detached.detached = true;
#ifdef _WIN32
    wchar_t edge[MAX_PATH];
    DWORD   size = sizeof(edge);
    if (RegGetValueW(HKEY_LOCAL_MACHINE, L"SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\App Paths\\msedge.exe", nullptr, RRF_RT_REG_SZ, nullptr, edge, &size) ==
        ERROR_SUCCESS) {
        if (spawn(narrow(edge), { "--app=" + url, "--window-size=1000,860" }, detached).started()) {
            return;
        }
    }
    ShellExecuteW(nullptr, L"open", widen(url).c_str(), nullptr, nullptr, SW_SHOWNORMAL);
#else
    for (const char * browser : { "google-chrome", "google-chrome-stable", "chromium", "chromium-browser", "microsoft-edge", "brave-browser" }) {
        if (on_path(browser)) {
            spawn(browser, { "--app=" + url, "--window-size=1000,860" }, detached);
            return;
        }
    }
    spawn("xdg-open", { url }, detached);
#endif
}

}  // namespace plat
