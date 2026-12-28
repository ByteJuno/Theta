#define _GNU_SOURCE
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <poll.h>
#include <pty.h>
#include <signal.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <unistd.h>

#define JNI(name) JNIEXPORT jint JNICALL Java_io_github_bytejuno_thetacore_terminal_NativePty_##name
#define CHUNK 16384

// Enumerate after fork so that concurrent opens in the VM cannot slip through.
// Avoid opendir/readdir (malloc locks) and a million fcntl calls on newer devices.
static int mark_close_on_exec(void) {
    struct entry { uint64_t ino; int64_t off; unsigned short len; unsigned char type; char name[]; };
    int dir = open("/proc/self/fd", O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    if (dir < 0) return -1;
    _Alignas(struct entry) char buffer[4096];
    for (;;) {
        long size = syscall(SYS_getdents64, dir, buffer, sizeof(buffer));
        if (size < 0 && errno == EINTR) continue;
        if (size <= 0) return (int)size;
        for (long at = 0; at < size;) {
            struct entry *item = (struct entry *)(buffer + at);
            int fd = 0;
            for (char *s = item->name; *s >= '0' && *s <= '9'; s++) fd = fd * 10 + *s - '0';
            if (fd >= 3 && fcntl(fd, F_SETFD, FD_CLOEXEC) < 0) return -1;
            at += item->len;
        }
    }
}

// The caller owns a single master fd and a single waitable session leader. All
// allocations, JVM access and UTF-8 conversion happen before forkpty().
JNI(spawn)(JNIEnv *env, jobject self, jbyteArray block, jboolean supervised, jintArray result) {
    (void)self;
    jsize n = (*env)->GetArrayLength(env, block);
    if (n < 4 || (*env)->GetArrayLength(env, result) != 2) return EINVAL;
    char *data = malloc(n);
    if (!data) return ENOMEM;
    (*env)->GetByteArrayRegion(env, block, 0, n, (jbyte *)data);
    size_t count = 0;
    for (jsize i = 0; i < n; ++i) if (!data[i]) ++count;
    if (count < 3 || data[n - 1]) { free(data); return EINVAL; }
    char **fields = calloc(count + 1, sizeof(char *));
    if (!fields) { free(data); return ENOMEM; }
    char *next = data;
    for (size_t i = 0; i < count; ++i) {
        fields[i] = next;
        next += strlen(next) + 1;
    }
    char *argv[] = {fields[1], "-c", fields[2], NULL};
    struct winsize size = {.ws_col = 80, .ws_row = 24};
    int master, ready[2], error = 0;
    if (pipe2(ready, O_CLOEXEC) < 0) { error = errno; goto done; }
    // A privileged launcher must leave the slave unclaimed for the existing
    // root supervisor to give its own setsid child a controlling terminal.
    int slave = -1;
    if (supervised && openpty(&master, &slave, NULL, NULL, &size) < 0) {
        error = errno;
        close(ready[0]);
        close(ready[1]);
        goto done;
    }
    pid_t pid = supervised ? fork() : forkpty(&master, NULL, NULL, &size);
    if (pid == 0) {
        if (supervised) {
            if (setsid() < 0) goto failed;
            for (int i = 0; i < 3; i++) if (dup2(slave, i) < 0) goto failed;
        }
        // Neither ART's signal mask nor its ignored signals belong in the shell.
        sigset_t empty;
        sigemptyset(&empty);
        sigprocmask(SIG_SETMASK, &empty, NULL);
        struct sigaction reset = {.sa_handler = SIG_DFL};
        sigemptyset(&reset.sa_mask);
        for (int s = 1; s < NSIG; ++s) sigaction(s, &reset, NULL);
        struct termios tty;
        if (tcgetattr(STDIN_FILENO, &tty) == 0) {
            tty.c_iflag |= IUTF8;
            tcsetattr(STDIN_FILENO, TCSANOW, &tty);
        }
        if (mark_close_on_exec() == 0 && chdir(fields[0]) == 0) execve(argv[0], argv, fields + 3);
failed:
        error = errno;
        ssize_t ignored = write(ready[1], &error, sizeof(error));
        (void)ignored;
        _exit(126);
    }
    if (pid < 0) error = errno;
    if (supervised) {
        close(slave);
        if (pid < 0) close(master);
    }
    close(ready[1]);
    if (pid > 0) {
        if (fcntl(master, F_SETFD, FD_CLOEXEC) < 0 || fcntl(master, F_SETFL, O_NONBLOCK) < 0) {
            error = errno;
        } else {
            ssize_t rc;
            do { rc = read(ready[0], &error, sizeof(error)); } while (rc < 0 && errno == EINTR);
            if (rc < 0) error = errno;
        }
        if (error) {
            close(master);
            kill(pid, SIGKILL);
            while (waitpid(pid, NULL, 0) < 0 && errno == EINTR) {}
        } else {
            jint pair[] = {master, pid};
            (*env)->SetIntArrayRegion(env, result, 0, 2, pair);
        }
    }
    close(ready[0]);
done:
    free(fields);
    free(data);
    return error;
}

// Only the reader thread closes the descriptor. A timeout lets it notice shell
// exit even when another job is still holding the slave open.
JNI(read)(JNIEnv *env, jobject self, jint fd, jbyteArray dst, jint timeout) {
    (void)self;
    struct pollfd p = {.fd = fd, .events = POLLIN};
    int ready = poll(&p, 1, timeout);
    if (ready <= 0) return ready == 0 || errno == EINTR ? 0 : -1;
    jbyte data[CHUNK];
    jsize capacity = (*env)->GetArrayLength(env, dst);
    ssize_t n = read(fd, data, capacity < CHUNK ? capacity : CHUNK);
    if (n < 0 && (errno == EAGAIN || errno == EINTR)) return 0;
    if (n <= 0) return -1;
    (*env)->SetByteArrayRegion(env, dst, 0, (jsize)n, data);
    return (jint)n;
}

JNI(write)(JNIEnv *env, jobject self, jint fd, jbyteArray src, jint offset) {
    (void)self;
    jsize length = (*env)->GetArrayLength(env, src);
    if (offset < 0 || offset >= length) return -1;
    jsize size = length - offset < CHUNK ? length - offset : CHUNK;
    jbyte data[CHUNK];
    (*env)->GetByteArrayRegion(env, src, offset, size, data);
    ssize_t n = write(fd, data, size);
    return n < 0 && (errno == EAGAIN || errno == EINTR) ? 0 : (jint)n;
}

JNI(resize)(JNIEnv *env, jobject self, jint fd, jint cols, jint rows) {
    (void)env; (void)self;
    struct winsize size = {.ws_col = (unsigned short)cols, .ws_row = (unsigned short)rows};
    return ioctl(fd, TIOCSWINSZ, &size);
}

// A job-control shell assigns background jobs their own process groups. Keep
// the leader waitable until cleanup, so its session ID cannot be recycled.
static void stop_session_jobs(pid_t leader) {
    DIR *dir = opendir("/proc");
    if (!dir) return;
    struct dirent *item;
    while ((item = readdir(dir)) != NULL) {
        pid_t job = (pid_t)atoi(item->d_name);
        if (job > 1 && job != leader && getsid(job) == leader) kill(job, SIGKILL);
    }
    closedir(dir);
}

JNI(exitCode)(JNIEnv *env, jobject self, jint pid) {
    (void)env; (void)self;
    siginfo_t info = {0};
    if (waitid(P_PID, pid, &info, WEXITED | WNOHANG | WNOWAIT) < 0) return errno == EINTR ? -1 : 127;
    if (!info.si_pid) return -1;
    stop_session_jobs(pid);
    int status;
    pid_t result = waitpid(pid, &status, WNOHANG);
    if (!result || (result < 0 && errno == EINTR)) return -1;
    if (result < 0) return 127;
    return WIFEXITED(status) ? WEXITSTATUS(status) : 128 + WTERMSIG(status);
}

JNI(stop)(JNIEnv *env, jobject self, jint fd, jint pid) {
    (void)env; (void)self;
    // Called under the same lock as waitpid(), before the PID can be recycled.
    pid_t fg = tcgetpgrp(fd);
    if (fg > 1 && fg != pid && getsid(fg) == pid) kill(-fg, SIGKILL);
    return kill(-pid, SIGKILL);
}

JNI(release)(JNIEnv *env, jobject self, jint fd) {
    (void)env; (void)self;
    return close(fd);
}
