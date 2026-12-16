// Arranca Node (nodejs-mobile) con el servicio de la app de LG. node::Start se puede llamar UNA vez por proceso:
// corre en su propio proceso (":node", NodeService) y para reiniciarlo se termina ese proceso.
// Lo que el servicio escribe en la consola va al registro de Android (etiqueta «lgnode»).
#include <jni.h>
#include <string>
#include <vector>
#include <cstring>
#include <cstdlib>
#include <pthread.h>
#include <unistd.h>
#include <android/log.h>

namespace node { int Start(int argc, char* argv[]); }

static int pipeFd[2];
static void* logLoop(void*) {
    char buf[1024]; ssize_t n;
    while ((n = read(pipeFd[0], buf, sizeof buf - 1)) > 0) {
        if (buf[n - 1] == '\n') n--;
        buf[n] = 0;
        __android_log_write(ANDROID_LOG_INFO, "lgnode", buf);
    }
    return nullptr;
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_tvchile_lgprueba_NodeBridge_start(JNIEnv* env, jclass, jobjectArray args) {
    setvbuf(stdout, nullptr, _IOLBF, 0); setvbuf(stderr, nullptr, _IONBF, 0);
    if (pipe(pipeFd) == 0) {
        dup2(pipeFd[1], STDOUT_FILENO); dup2(pipeFd[1], STDERR_FILENO);
        pthread_t t; pthread_create(&t, nullptr, logLoop, nullptr); pthread_detach(t);
    }
    // Node pide que los argumentos estén seguidos en memoria
    jsize n = env->GetArrayLength(args);
    std::vector<std::string> parts;
    size_t total = 0;
    for (jsize i = 0; i < n; i++) {
        auto s = (jstring) env->GetObjectArrayElement(args, i);
        const char* c = env->GetStringUTFChars(s, nullptr);
        parts.emplace_back(c); total += strlen(c) + 1;
        env->ReleaseStringUTFChars(s, c);
    }
    char* block = (char*) calloc(total, 1);
    std::vector<char*> argv;
    char* p = block;
    for (auto& s : parts) { strcpy(p, s.c_str()); argv.push_back(p); p += s.size() + 1; }
    return node::Start((int) argv.size(), argv.data());
}
