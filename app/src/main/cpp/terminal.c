#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <fcntl.h>
#include <signal.h>
#include <errno.h>
#include <sys/ioctl.h>
#include <sys/wait.h>

JNIEXPORT jintArray JNICALL Java_dev_phoneserver_app_NativePty_spawn(JNIEnv *env, jobject self, jobjectArray args, jobjectArray vars, jstring cwd) {
    (void)self;
    int count = (*env)->GetArrayLength(env, args), ec = (*env)->GetArrayLength(env, vars);
    char **argv = calloc(count + 1, sizeof(char*));
    char **envp = calloc(ec + 1, sizeof(char*));
    for (int i = 0; i < count; i++) {
        jstring s = (*env)->GetObjectArrayElement(env, args, i);
        const char *p = (*env)->GetStringUTFChars(env, s, 0);
        argv[i] = strdup(p); (*env)->ReleaseStringUTFChars(env, s, p); (*env)->DeleteLocalRef(env, s);
    }
    for (int i = 0; i < ec; i++) {
        jstring s = (*env)->GetObjectArrayElement(env, vars, i);
        const char *p = (*env)->GetStringUTFChars(env, s, 0);
        envp[i] = strdup(p); (*env)->ReleaseStringUTFChars(env, s, p); (*env)->DeleteLocalRef(env, s);
    }
    const char *dir = (*env)->GetStringUTFChars(env, cwd, 0);
    int fd = posix_openpt(O_RDWR | O_NOCTTY | O_CLOEXEC), pid = -1;
    if (fd >= 0 && grantpt(fd) == 0 && unlockpt(fd) == 0) {
        char slave[128];
        if (ptsname_r(fd, slave, sizeof(slave)) == 0) {
            pid = fork();
            if (pid == 0) {
                setsid();
                int sfd = open(slave, O_RDWR);
                if (sfd < 0) _exit(126);
                ioctl(sfd, TIOCSCTTY, 0);
                dup2(sfd, 0); dup2(sfd, 1); dup2(sfd, 2);
                if (sfd > 2) close(sfd);
                close(fd);
                if (chdir(dir) != 0) _exit(126);
                execve(argv[0], argv, envp);
                const char message[] = "\r\n실행 엔진을 시작하지 못했습니다.\r\n";
                write(2, message, sizeof(message)-1);
                _exit(127);
            }
        }
    }
    (*env)->ReleaseStringUTFChars(env, cwd, dir);
    for (int i=0;i<count;i++) free(argv[i]); free(argv);
    for (int i=0;i<ec;i++) free(envp[i]); free(envp);
    if (pid < 0 && fd >= 0) { close(fd); fd = -1; }
    jint result[] = {fd, pid}; jintArray out = (*env)->NewIntArray(env, 2);
    (*env)->SetIntArrayRegion(env, out, 0, 2, result); return out;
}
JNIEXPORT jbyteArray JNICALL Java_dev_phoneserver_app_NativePty_read(JNIEnv *e,jobject o,jint fd) {
    (void)o; char buf[8192]; ssize_t n;
    do { n=read(fd,buf,sizeof(buf)); } while(n<0 && errno==EINTR);
    if(n<=0) return NULL;
    jbyteArray a=(*e)->NewByteArray(e,n); (*e)->SetByteArrayRegion(e,a,0,n,(jbyte*)buf); return a;
}
JNIEXPORT void JNICALL Java_dev_phoneserver_app_NativePty_write(JNIEnv *e,jobject o,jint fd,jbyteArray data) {
    (void)o; jsize n=(*e)->GetArrayLength(e,data); jbyte *p=(*e)->GetByteArrayElements(e,data,0);
    ssize_t off=0; while(off<n) { ssize_t w=write(fd,p+off,n-off); if(w<0 && errno==EINTR) continue; if(w<=0) break; off+=w; }
    (*e)->ReleaseByteArrayElements(e,data,p,JNI_ABORT);
}
JNIEXPORT void JNICALL Java_dev_phoneserver_app_NativePty_resize(JNIEnv *e,jobject o,jint fd,jint cols,jint rows) {
    (void)e;(void)o; struct winsize sz={.ws_row=rows,.ws_col=cols}; ioctl(fd,TIOCSWINSZ,&sz);
}
JNIEXPORT jint JNICALL Java_dev_phoneserver_app_NativePty_waitFor(JNIEnv *e,jobject o,jint pid) {
    (void)e;(void)o; int status; while(waitpid(pid,&status,0)<0) { if(errno!=EINTR) return -1; }
    return WIFEXITED(status)?WEXITSTATUS(status):128+WTERMSIG(status);
}
JNIEXPORT void JNICALL Java_dev_phoneserver_app_NativePty_signal(JNIEnv *e,jobject o,jint pid,jint sig) { (void)e;(void)o; if(pid>0) kill(-pid,sig); }
JNIEXPORT void JNICALL Java_dev_phoneserver_app_NativePty_close(JNIEnv *e,jobject o,jint fd) { (void)e;(void)o; if(fd>=0) close(fd); }
