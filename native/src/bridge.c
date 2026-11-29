// pocketbolt-bridge: the guest's end of the app's unix socket. Static, so it runs in
// any rootfs. A filesystem socket in app-private storage, rather than a localhost
// port, means no other app on the phone can reach it.
//
//   pocketbolt-bridge mcp            stdio MCP server: pipes bytes both ways
//   pocketbolt-bridge call NAME ...  one request: prints the reply, exits with its code
//
// Invoked under another name (a symlink called "phone" or "open-url"), it acts as
// `call <name> args...`.
//
// Wire: the client's first line is "mcp\t<session>\n" or "call\t<session>\t<argc>\n"
// followed by argc arguments, each "<length>\n<bytes>". A call is answered with
// "<exit code>\n<text>" and EOF.
#include <errno.h>
#include <poll.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

static int put(int fd, const char *b, size_t n) {
    while (n) {
        ssize_t w = write(fd, b, n);
        if (w < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        b += w;
        n -= (size_t) w;
    }
    return 0;
}

static int dial(void) {
    const char *path = getenv("POCKETBOLT_SOCK");
    if (!path) path = "/pocketbolt/bridge.sock";
    struct sockaddr_un a = {.sun_family = AF_UNIX};
    if (strlen(path) >= sizeof a.sun_path) return -1;
    strcpy(a.sun_path, path);
    int s = socket(AF_UNIX, SOCK_STREAM, 0);
    if (s < 0) return -1;
    if (connect(s, (struct sockaddr *) &a, sizeof a) != 0) {
        close(s);
        return -1;
    }
    return s;
}

static int pump(int s) {
    static char b[65536];
    struct pollfd p[2] = {{.fd = 0, .events = POLLIN}, {.fd = s, .events = POLLIN}};
    for (;;) {
        if (poll(p, 2, -1) < 0) {
            if (errno == EINTR) continue;
            return 1;
        }
        if (p[0].revents) {
            ssize_t n = read(0, b, sizeof b);
            if (n <= 0) {
                shutdown(s, SHUT_WR);
                p[0].fd = -1; // keep draining replies
            } else if (put(s, b, (size_t) n)) {
                return 1;
            }
        }
        if (p[1].revents) {
            ssize_t n = read(s, b, sizeof b);
            if (n <= 0) return n == 0 ? 0 : 1;
            if (put(1, b, (size_t) n)) return 1;
        }
    }
}

static int call(int s, int argc, char **argv) {
    const char *session = getenv("POCKETBOLT_SESSION");
    char head[512];
    snprintf(head, sizeof head, "call\t%s\t%d\n", session ? session : "", argc);
    if (put(s, head, strlen(head))) return 1;
    for (int i = 0; i < argc; i++) {
        size_t n = strlen(argv[i]);
        snprintf(head, sizeof head, "%zu\n", n);
        if (put(s, head, strlen(head)) || put(s, argv[i], n)) return 1;
    }
    shutdown(s, SHUT_WR);
    char b[65536];
    ssize_t n;
    int code = 0, in_head = 1;
    while ((n = read(s, b, sizeof b)) > 0) {
        char *p = b, *end = b + n;
        while (in_head && p < end) {
            if (*p == '\n') in_head = 0;
            else if (*p >= '0' && *p <= '9') code = code * 10 + (*p - '0');
            p++;
        }
        if (p < end && put(code ? 2 : 1, p, (size_t) (end - p))) return 1;
    }
    return in_head ? 1 : code;
}

int main(int argc, char **argv) {
    const char *self = strrchr(argv[0], '/');
    self = self ? self + 1 : argv[0];
    int s = dial();
    if (s < 0) {
        fprintf(stderr, "%s: the Pocketbolt app is not reachable: %s\n", self, strerror(errno));
        return 69;
    }
    if (strcmp(self, "pocketbolt-bridge") != 0) {
        argv[0] = (char *) self;
        return call(s, argc, argv);
    }
    if (argc >= 2 && strcmp(argv[1], "mcp") == 0) {
        const char *session = getenv("POCKETBOLT_SESSION");
        char head[512];
        snprintf(head, sizeof head, "mcp\t%s\n", session ? session : "");
        if (put(s, head, strlen(head))) return 1;
        return pump(s);
    }
    if (argc >= 3 && strcmp(argv[1], "call") == 0) return call(s, argc - 2, argv + 2);
    fprintf(stderr, "usage: pocketbolt-bridge mcp | call NAME [ARG...]\n");
    return 64;
}
