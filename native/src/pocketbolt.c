// JNI helpers for app.pocketbolt.guest.Native.
//
// java.lang.ProcessBuilder cannot allocate a pty and does not start a new
// session, and Pocketbolt needs both: a pty so commands behave as they would in a
// terminal, and a session so a Stop button has something to aim at.
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <pty.h>
#include <signal.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

static char **to_argv(JNIEnv *env, jobjectArray a) {
    jsize n = (*env)->GetArrayLength(env, a);
    char **v = calloc((size_t) n + 1, sizeof(char *));
    for (jsize i = 0; v && i < n; i++) {
        jstring s = (jstring) (*env)->GetObjectArrayElement(env, a, i);
        const char *c = (*env)->GetStringUTFChars(env, s, NULL);
        v[i] = strdup(c);
        (*env)->ReleaseStringUTFChars(env, s, c);
        (*env)->DeleteLocalRef(env, s);
    }
    return v;
}

static void free_argv(char **v) {
    if (!v) return;
    for (char **p = v; *p; p++) free(*p);
    free(v);
}

// Only async-signal-safe calls between fork and exec: the JVM is multithreaded.
static void child(char **argv, char **envp, const char *cwd) {
    sigset_t none;
    sigemptyset(&none);
    sigprocmask(SIG_SETMASK, &none, NULL);
    for (int s = 1; s < NSIG; s++) signal(s, SIG_DFL);
    for (int fd = 3; fd < 1024; fd++) close(fd);
    if (chdir(cwd) != 0) _exit(126);
    execve(argv[0], argv, envp);
    static const char msg[] = "pocketbolt: exec failed\n";
    ssize_t ignored = write(2, msg, sizeof msg - 1);
    (void) ignored;
    _exit(127);
}

// fds out: pty -> {master}; pipes -> {stdin, stdout, stderr}. Returns pid or -errno.
JNIEXPORT jint JNICALL
Java_app_pocketbolt_guest_Native_spawn(JNIEnv *env, jclass cls, jobjectArray jargv, jobjectArray jenv,
                                    jstring jcwd, jint cols, jint rows, jintArray jfds) {
    (void) cls;
    char **argv = to_argv(env, jargv), **envp = to_argv(env, jenv);
    const char *cwd = (*env)->GetStringUTFChars(env, jcwd, NULL);
    jint out[3] = {-1, -1, -1};
    pid_t pid;

    if (cols > 0) {
        struct winsize ws = {.ws_row = (unsigned short) rows, .ws_col = (unsigned short) cols};
        int master = -1;
        pid = forkpty(&master, NULL, NULL, &ws);
        if (pid == 0) child(argv, envp, cwd);
        if (pid > 0) {
            fcntl(master, F_SETFD, FD_CLOEXEC);
            out[0] = master;
        }
    } else {
        int i[2], o[2], e[2];
        if (pipe2(i, O_CLOEXEC) || pipe2(o, O_CLOEXEC) || pipe2(e, O_CLOEXEC)) {
            pid = -1;
        } else {
            pid = fork();
            if (pid == 0) {
                setsid();
                dup2(i[0], 0);
                dup2(o[1], 1);
                dup2(e[1], 2);
                child(argv, envp, cwd);
            }
            int saved = errno;
            close(i[0]);
            close(o[1]);
            close(e[1]);
            errno = saved;
            out[0] = i[1];
            out[1] = o[0];
            out[2] = e[0];
        }
    }
    int err = errno;
    (*env)->ReleaseStringUTFChars(env, jcwd, cwd);
    free_argv(argv);
    free_argv(envp);
    if (pid < 0) return -err;
    (*env)->SetIntArrayRegion(env, jfds, 0, 3, out);
    return pid;
}

// Blocks. Exit code, or 128+signal.
JNIEXPORT jint JNICALL
Java_app_pocketbolt_guest_Native_waitFor(JNIEnv *env, jclass cls, jint pid) {
    (void) env; (void) cls;
    int st = 0;
    while (waitpid(pid, &st, 0) < 0) {
        if (errno != EINTR) return -errno;
    }
    if (WIFEXITED(st)) return WEXITSTATUS(st);
    if (WIFSIGNALED(st)) return 128 + WTERMSIG(st);
    return -1;
}

// pid < 0 signals the process group, as kill(2) does.
JNIEXPORT jint JNICALL
Java_app_pocketbolt_guest_Native_kill(JNIEnv *env, jclass cls, jint pid, jint sig) {
    (void) env; (void) cls;
    return kill(pid, sig) == 0 ? 0 : -errno;
}
