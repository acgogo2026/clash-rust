#include <jni.h>
#include <cerrno>
#include <csignal>
#include <cstring>
#include <fcntl.h>
#include <mutex>
#include <string>
#include <sys/prctl.h>
#include <sys/wait.h>
#include <unistd.h>
#include <unordered_set>

extern char **environ;

namespace {
std::mutex processMutex;
std::unordered_set<pid_t> children;

std::string shellQuote(const std::string &value) {
    std::string quoted = "'";
    for (char character : value) quoted += character == '\'' ? "'\\''" : std::string(1, character);
    return quoted + "'";
}

std::string stringValue(JNIEnv *env, jstring value) {
    const char *text = env->GetStringUTFChars(value, nullptr);
    if (text == nullptr) return {};
    std::string result(text);
    env->ReleaseStringUTFChars(value, text);
    return result;
}

jint fail(JNIEnv *env, const char *operation, int error) {
    std::string message = std::string(operation) + ": " + std::strerror(error);
    env->ThrowNew(env->FindClass("java/io/IOException"), message.c_str());
    return -1;
}

bool alive(pid_t pid) {
    if (children.count(pid) == 0) return false;
    int status;
    pid_t result;
    do {
        result = waitpid(pid, &status, WNOHANG);
    } while (result < 0 && errno == EINTR);
    if (result == 0) return true;
    children.erase(pid);
    return false;
}

[[noreturn]] void childFailure(int errorFd) {
    int error = errno;
    ssize_t written;
    do {
        written = write(errorFd, &error, sizeof(error));
    } while (written < 0 && errno == EINTR);
    _exit(127);
}
}

extern "C" JNIEXPORT jint JNICALL
Java_io_github_clashverge_android_CoreProcess_start(
        JNIEnv *env, jclass, jstring executableValue, jstring homeValue,
        jstring configValue, jint tunFd, jstring logValue) {
    std::lock_guard<std::mutex> lock(processMutex);
    if (executableValue == nullptr || homeValue == nullptr || configValue == nullptr
            || logValue == nullptr || tunFd < -1) {
        return fail(env, "Invalid core arguments", EINVAL);
    }
    std::string executable = stringValue(env, executableValue);
    std::string home = stringValue(env, homeValue);
    std::string config = stringValue(env, configValue);
    std::string log = stringValue(env, logValue);
    if (env->ExceptionCheck()) return -1;
    std::string ready = config + ".ready";
    if (unlink(ready.c_str()) < 0 && errno != ENOENT) return fail(env, "Clear core readiness", errno);
    // The controller opens before providers and cached selections finish loading.
    std::string postUp = ": > " + shellQuote(ready);

    int duplicate = tunFd >= 0 ? fcntl(tunFd, F_DUPFD_CLOEXEC, 10) : -1;
    if (tunFd >= 0 && duplicate < 0) return fail(env, "Duplicate VPN descriptor", errno);
    int logFd = open(log.c_str(), O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC, 0600);
    if (logFd < 0) {
        int error = errno;
        if (duplicate >= 0) close(duplicate);
        return fail(env, "Open core log", error);
    }
    int errorPipe[2];
    if (pipe2(errorPipe, O_CLOEXEC) < 0) {
        int error = errno;
        if (duplicate >= 0) close(duplicate);
        close(logFd);
        return fail(env, "Create core status pipe", error);
    }
    const int errorFd = fcntl(errorPipe[1], F_DUPFD_CLOEXEC, 10);
    if (errorFd < 0) {
        int error = errno;
        if (duplicate >= 0) close(duplicate);
        close(logFd);
        close(errorPipe[0]);
        close(errorPipe[1]);
        return fail(env, "Duplicate core status pipe", error);
    }
    close(errorPipe[1]);
    errorPipe[1] = errorFd;
    char *args[] = {executable.data(), const_cast<char *>("-d"), home.data(),
                   const_cast<char *>("-f"), config.data(), const_cast<char *>("-post-up"), postUp.data(), nullptr};
    const pid_t parent = getpid();
    const pid_t pid = fork();
    if (pid == 0) {
        // ART is multithreaded: no JNI, allocation, or C++ cleanup may run after fork.
        close(errorPipe[0]);
        if (prctl(PR_SET_PDEATHSIG, SIGTERM) < 0 || getppid() != parent) {
            errno = ESRCH;
            childFailure(errorPipe[1]);
        }
        if (dup2(logFd, STDOUT_FILENO) < 0 || dup2(logFd, STDERR_FILENO) < 0) {
            childFailure(errorPipe[1]);
        }
        // The runtime YAML uses file-descriptor: 3; dup2 clears FD_CLOEXEC.
        if (duplicate >= 0) {
            if (dup2(duplicate, 3) < 0) childFailure(errorPipe[1]);
            close(duplicate);
        }
        execve(executable.c_str(), args, environ);
        childFailure(errorPipe[1]);
    }
    const int forkError = errno;
    if (duplicate >= 0) close(duplicate);
    close(logFd);
    close(errorPipe[1]);
    if (pid < 0) {
        close(errorPipe[0]);
        return fail(env, "Start core process", forkError);
    }
    int execError = 0;
    ssize_t bytes;
    do {
        bytes = read(errorPipe[0], &execError, sizeof(execError));
    } while (bytes < 0 && errno == EINTR);
    const int readError = errno;
    close(errorPipe[0]);
    if (bytes != 0) {
        kill(pid, SIGKILL);
        while (waitpid(pid, nullptr, 0) < 0 && errno == EINTR) {}
        return fail(env, "Execute core", bytes > 0 ? execError : readError);
    }
    children.insert(pid);
    return pid;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_clashverge_android_CoreProcess_isAlive(JNIEnv *, jclass, jint pid) {
    std::lock_guard<std::mutex> lock(processMutex);
    return alive(pid) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_clashverge_android_CoreProcess_stop(JNIEnv *, jclass, jint pid) {
    std::lock_guard<std::mutex> lock(processMutex);
    if (!alive(pid)) return;
    kill(pid, SIGTERM);
    for (int attempt = 0; attempt < 40; attempt++) {
        if (!alive(pid)) return;
        usleep(50000);
    }
    kill(pid, SIGKILL);
    while (waitpid(pid, nullptr, 0) < 0 && errno == EINTR) {}
    children.erase(pid);
}
