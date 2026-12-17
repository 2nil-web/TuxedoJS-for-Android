#include <jni.h>
#include <android/log.h>
#include <stdlib.h>
#include <string.h>
#include <stdio.h>
#include <stdint.h>
#include <sys/time.h>
#include "quickjs.h"

#define LOG_TAG "TuxedoJS"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

typedef struct Timer {
    int id;
    int64_t due_ms;
    int interval_ms; /* 0 = once */
    JSValue func;
    int argc;
    JSValue *argv;
    struct Timer *next;
} Timer;

typedef struct {
    JSRuntime *rt;
    JSContext *ctx;
    JavaVM *vm;
    jobject engine_obj; /* global ref */
    jmethodID m_onLog;
    jmethodID m_onRender;
    jmethodID m_onUpdate;
    jmethodID m_onSetWidget;
    jmethodID m_onRenderScreen;
    jmethodID m_onClear;
    jmethodID m_onClearLog;
    jmethodID m_onScreens;
    jmethodID m_onValues;
    jmethodID m_onEmit;
    jmethodID m_onExit;
    jmethodID m_sshKeys;
    jmethodID m_sshConnect;
    jmethodID m_wolSend;
    jmethodID m_netInterfaces;
    jmethodID m_connExec;
    jmethodID m_connShell;
    jmethodID m_connClose;
    jmethodID m_shellWrite;
    jmethodID m_shellResize;
    jmethodID m_shellClose;

    Timer *timers;
    int next_timer_id;
    int exit_requested;

    /* Permissions effectives (en-tete tuxedo:permissions ou magasin). */
    char **perms;
    int perm_count;
} Engine;

static int64_t now_ms(void) {
    struct timeval tv;
    gettimeofday(&tv, NULL);
    return (int64_t)tv.tv_sec * 1000 + tv.tv_usec / 1000;
}

static JNIEnv *get_env(Engine *e) {
    JNIEnv *env = NULL;
    if ((*e->vm)->GetEnv(e->vm, (void**)&env, JNI_VERSION_1_6) != JNI_OK) {
        if ((*e->vm)->AttachCurrentThread(e->vm, &env, NULL) != JNI_OK) return NULL;
    }
    return env;
}

static char *dup_cstr(const char *s) { if (!s) return NULL; return strdup(s); }

static char *js_to_cstring(JSContext *ctx, JSValueConst v) {
    const char *s = JS_ToCString(ctx, v);
    if (!s) return NULL;
    char *out = strdup(s);
    JS_FreeCString(ctx, s);
    return out;
}

static jstring jstr(JNIEnv *env, const char *s) { return (*env)->NewStringUTF(env, s ? s : ""); }

static char *from_jstring(JNIEnv *env, jstring s) {
    if (!s) return NULL;
    const char *p = (*env)->GetStringUTFChars(env, s, NULL);
    if (!p) return NULL;
    char *out = strdup(p);
    (*env)->ReleaseStringUTFChars(env, s, p);
    return out;
}

static void call_void(Engine *e, jmethodID m) {
    JNIEnv *env = get_env(e); if (!env) return;
    (*env)->CallVoidMethod(env, e->engine_obj, m);
}
static void call_void_string(Engine *e, jmethodID m, const char *a) {
    JNIEnv *env = get_env(e); if (!env) return;
    jstring ja = jstr(env, a); (*env)->CallVoidMethod(env, e->engine_obj, m, ja); (*env)->DeleteLocalRef(env, ja);
}
static void call_void_2strings(Engine *e, jmethodID m, const char *a, const char *b) {
    JNIEnv *env = get_env(e); if (!env) return;
    jstring ja = jstr(env, a); jstring jb = jstr(env, b);
    (*env)->CallVoidMethod(env, e->engine_obj, m, ja, jb);
    (*env)->DeleteLocalRef(env, ja); (*env)->DeleteLocalRef(env, jb);
}
static char *call_string_string(Engine *e, jmethodID m, const char *a) {
    JNIEnv *env = get_env(e); if (!env) return NULL;
    jstring ja = jstr(env, a);
    jstring jr = (jstring)(*env)->CallObjectMethod(env, e->engine_obj, m, ja);
    (*env)->DeleteLocalRef(env, ja);
    char *out = from_jstring(env, jr); if (jr) (*env)->DeleteLocalRef(env, jr); return out;
}
static char *call_string_2strings(Engine *e, jmethodID m, const char *a, const char *b) {
    JNIEnv *env = get_env(e); if (!env) return NULL;
    jstring ja=jstr(env,a); jstring jb=jstr(env,b);
    jstring jr=(jstring)(*env)->CallObjectMethod(env,e->engine_obj,m,ja,jb);
    (*env)->DeleteLocalRef(env,ja); (*env)->DeleteLocalRef(env,jb);
    char *out=from_jstring(env,jr); if(jr)(*env)->DeleteLocalRef(env,jr); return out;
}
static char *call_string_3strings(Engine *e, jmethodID m, const char *a, const char *b, const char *c) {
    JNIEnv *env = get_env(e); if (!env) return NULL;
    jstring ja=jstr(env,a); jstring jb=jstr(env,b); jstring jc=jstr(env,c);
    jstring jr=(jstring)(*env)->CallObjectMethod(env,e->engine_obj,m,ja,jb,jc);
    (*env)->DeleteLocalRef(env,ja); (*env)->DeleteLocalRef(env,jb); (*env)->DeleteLocalRef(env,jc);
    char *out=from_jstring(env,jr); if(jr)(*env)->DeleteLocalRef(env,jr); return out;
}

static JSValue json_stringify(JSContext *ctx, JSValueConst v) {
    JSValue global = JS_GetGlobalObject(ctx);
    JSValue JSON = JS_GetPropertyStr(ctx, global, "JSON");
    JSValue stringify = JS_GetPropertyStr(ctx, JSON, "stringify");
    JSValue res = JS_Call(ctx, stringify, JSON, 1, &v);
    JS_FreeValue(ctx, stringify); JS_FreeValue(ctx, JSON); JS_FreeValue(ctx, global);
    return res;
}
static char *to_json(JSContext *ctx, JSValueConst v) {
    if (JS_IsUndefined(v)) return dup_cstr("null");
    JSValue s = json_stringify(ctx, v);
    if (JS_IsException(s)) { JS_FreeValue(ctx, JS_GetException(ctx)); return dup_cstr("null"); }
    char *out = js_to_cstring(ctx, s);
    JS_FreeValue(ctx, s);
    return out ? out : dup_cstr("null");
}
static JSValue parse_json(JSContext *ctx, const char *json) {
    if (!json) return JS_NULL;
    JSValue global = JS_GetGlobalObject(ctx);
    JSValue JSON = JS_GetPropertyStr(ctx, global, "JSON");
    JSValue parse = JS_GetPropertyStr(ctx, JSON, "parse");
    JSValue j = JS_NewString(ctx, json);
    JSValue argv[1] = { j };
    JSValue res = JS_Call(ctx, parse, JSON, 1, argv);
    JS_FreeValue(ctx, j); JS_FreeValue(ctx, parse); JS_FreeValue(ctx, JSON); JS_FreeValue(ctx, global);
    return res;
}

static JSValue js_named_error(JSContext *ctx, const char *name, const char *message) {
    JSValue err = JS_NewError(ctx);
    JS_SetPropertyStr(ctx, err, "name", JS_NewString(ctx, name ? name : "Error"));
    JS_SetPropertyStr(ctx, err, "message", JS_NewString(ctx, message ? message : "error"));
    return err;
}

static JSValue reject_named(JSContext *ctx, const char *name, const char *message) {
    JSValue funcs[2];
    JSValue promise = JS_NewPromiseCapability(ctx, funcs);
    JSValue err = js_named_error(ctx, name, message);
    JSValue r = JS_Call(ctx, funcs[1], JS_UNDEFINED, 1, &err);
    JS_FreeValue(ctx, r);
    JS_FreeValue(ctx, err);
    JS_FreeValue(ctx, funcs[0]);
    JS_FreeValue(ctx, funcs[1]);
    return promise;
}

static int has_permission(Engine *e, const char *permission) {
    if (!e || !permission) return 0;
    if (strcmp(permission, "ui") == 0) return 1;
    for (int i = 0; i < e->perm_count; i++) {
        if (e->perms[i] && strcmp(e->perms[i], permission) == 0) return 1;
    }
    return 0;
}

static void free_permissions(Engine *e) {
    if (!e) return;
    for (int i = 0; i < e->perm_count; i++) free(e->perms[i]);
    free(e->perms);
    e->perms = NULL;
    e->perm_count = 0;
}

/* Remplace la liste des permissions a partir d'un tableau JSON de chaines. */
static void set_permissions_json(Engine *e, const char *json) {
    if (!e || !e->ctx) return;
    free_permissions(e);
    if (!json) return;
    JSValue v = parse_json(e->ctx, json);
    if (JS_IsException(v)) { JS_FreeValue(e->ctx, JS_GetException(e->ctx)); return; }
    if (JS_IsArray(e->ctx, v)) {
        JSValue lenv = JS_GetPropertyStr(e->ctx, v, "length");
        int32_t n = 0;
        JS_ToInt32(e->ctx, &n, lenv);
        JS_FreeValue(e->ctx, lenv);
        for (int32_t i = 0; i < n; i++) {
            JSValue item = JS_GetPropertyUint32(e->ctx, v, (uint32_t)i);
            if (JS_IsString(item)) {
                char *s = js_to_cstring(e->ctx, item);
                if (s) {
                    char **grown = (char**)realloc(e->perms, sizeof(char*) * (size_t)(e->perm_count + 1));
                    if (grown) {
                        e->perms = grown;
                        e->perms[e->perm_count++] = s;
                    } else {
                        free(s);
                    }
                }
            }
            JS_FreeValue(e->ctx, item);
        }
    }
    JS_FreeValue(e->ctx, v);
}

static Engine *get_engine(JSContext *ctx) { return (Engine*)JS_GetContextOpaque(ctx); }

static void report_js_exception(Engine *e) {
    JSValue ex = JS_GetException(e->ctx);
    char *msg = js_to_cstring(e->ctx, ex);
    JSValue stack = JS_GetPropertyStr(e->ctx, ex, "stack");
    char *st = JS_IsUndefined(stack) ? NULL : js_to_cstring(e->ctx, stack);
    if (st && *st) { char buf[8192]; snprintf(buf,sizeof(buf),"%s\n%s", msg?msg:"error", st); call_void_2strings(e,e->m_onLog,"error",buf); }
    else call_void_2strings(e,e->m_onLog,"error", msg?msg:"JS error");
    free(msg); free(st); JS_FreeValue(e->ctx, stack); JS_FreeValue(e->ctx, ex);
}

/* ---- JS API ---- */
static JSValue js_log(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    (void)this_val; Engine *e = get_engine(ctx);
    const char *level = argc > 0 ? JS_ToCString(ctx, argv[0]) : NULL;
    const char *msg = argc > 1 ? JS_ToCString(ctx, argv[1]) : NULL;
    call_void_2strings(e, e->m_onLog, (level && *level) ? level : "info", msg ? msg : "");
    if (level) JS_FreeCString(ctx, level);
    if (msg) JS_FreeCString(ctx, msg);
    return JS_UNDEFINED;
}

/* console.log/info/warn/error/debug : concatene tous les arguments comme PC. */
static char *join_console_args(JSContext *ctx, int argc, JSValueConst *argv) {
    size_t len = 0, cap = 64;
    char *out = (char*)malloc(cap);
    if (!out) return NULL;
    out[0] = '\0';
    for (int i = 0; i < argc; i++) {
        char *s = js_to_cstring(ctx, argv[i]);
        size_t slen = s ? strlen(s) : 0;
        size_t need = len + (i ? 1 : 0) + slen + 1;
        if (need > cap) {
            while (cap < need) cap *= 2;
            char *grown = (char*)realloc(out, cap);
            if (!grown) { free(out); free(s); return NULL; }
            out = grown;
        }
        if (i) out[len++] = ' ';
        if (slen) memcpy(out + len, s, slen);
        len += slen;
        out[len] = '\0';
        free(s);
    }
    return out;
}

static JSValue js_console_log_impl(JSContext *ctx, int argc, JSValueConst *argv, const char *level) {
    Engine *e = get_engine(ctx);
    char *msg = join_console_args(ctx, argc, argv);
    call_void_2strings(e, e->m_onLog, level ? level : "info", msg ? msg : "");
    free(msg);
    return JS_UNDEFINED;
}
static JSValue js_console_log(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    (void)this_val; return js_console_log_impl(ctx, argc, argv, "log");
}
static JSValue js_console_info(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    (void)this_val; return js_console_log_impl(ctx, argc, argv, "info");
}
static JSValue js_console_warn(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    (void)this_val; return js_console_log_impl(ctx, argc, argv, "warn");
}
static JSValue js_console_error(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    (void)this_val; return js_console_log_impl(ctx, argc, argv, "error");
}
static JSValue js_console_debug(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    (void)this_val; return js_console_log_impl(ctx, argc, argv, "debug");
}
static JSValue js_clear_log(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    (void)this_val; (void)argc; (void)argv;
    Engine *e = get_engine(ctx);
    call_void(e, e->m_onClearLog);
    return JS_UNDEFINED;
}
static JSValue js_exit(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    (void)this_val; (void)argc; (void)argv; Engine *e = get_engine(ctx);
    e->exit_requested = 1; call_void_string(e, e->m_onExit, ""); return JS_UNDEFINED;
}
static JSValue js_render(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    (void)this_val; Engine *e = get_engine(ctx);
    if (argc < 1) return JS_ThrowTypeError(ctx, "tux.render expects a document");
    char *json = JS_IsString(argv[0]) ? js_to_cstring(ctx, argv[0]) : to_json(ctx, argv[0]);
    char *err = call_string_string(e, e->m_onRender, json ? json : "null"); free(json);
    if (err && err[0]) { JSValue ex = JS_ThrowInternalError(ctx, "%s", err); free(err); return ex; }
    free(err); return JS_UNDEFINED;
}
static JSValue js_update(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    (void)this_val; Engine *e = get_engine(ctx);
    if (argc < 2) return JS_ThrowTypeError(ctx, "tux.update expects (screenId, patch)");
    char *id = js_to_cstring(ctx, argv[0]);
    char *patch = JS_IsString(argv[1]) ? js_to_cstring(ctx, argv[1]) : to_json(ctx, argv[1]);
    char *err = call_string_2strings(e, e->m_onUpdate, id?id:"", patch?patch:"{}");
    free(id); free(patch);
    if (err && err[0]) { JSValue ex = JS_ThrowInternalError(ctx, "%s", err); free(err); return ex; }
    free(err); return JS_UNDEFINED;
}
static JSValue js_set_widget(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    (void)this_val; Engine *e = get_engine(ctx);
    if (argc < 3) return JS_ThrowTypeError(ctx, "tux.setWidget expects (screenId, widgetId, patch)");
    char *sid = js_to_cstring(ctx, argv[0]); char *wid = js_to_cstring(ctx, argv[1]);
    char *patch = JS_IsString(argv[2]) ? js_to_cstring(ctx, argv[2]) : to_json(ctx, argv[2]);
    char *err = call_string_3strings(e, e->m_onSetWidget, sid?sid:"", wid?wid:"", patch?patch:"{}");
    free(sid); free(wid); free(patch);
    if (err && err[0]) { JSValue ex = JS_ThrowInternalError(ctx, "%s", err); free(err); return ex; }
    free(err); return JS_UNDEFINED;
}
static JSValue js_render_screen(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    (void)this_val; Engine *e = get_engine(ctx);
    const char *id = (argc > 0 && !JS_IsUndefined(argv[0]) && !JS_IsNull(argv[0])) ? JS_ToCString(ctx, argv[0]) : NULL;
    call_void_string(e, e->m_onRenderScreen, id?id:""); if (id) JS_FreeCString(ctx, id); return JS_UNDEFINED;
}
static JSValue js_clear(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    (void)this_val; Engine *e = get_engine(ctx);
    // Comme sur PC : tux.clear("screenId") vide un ecran, tux.clear() vide la console.
    if (argc > 0 && JS_IsString(argv[0])) {
        const char *id = JS_ToCString(ctx, argv[0]);
        call_void_string(e, e->m_onClear, id ? id : "");
        if (id) JS_FreeCString(ctx, id);
    } else {
        call_void(e, e->m_onClearLog);
    }
    return JS_UNDEFINED;
}
static JSValue js_screens(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    (void)this_val; (void)argc; (void)argv; Engine *e = get_engine(ctx);
    JNIEnv *env = get_env(e); if (!env) return JS_NewArray(ctx);
    jstring jr = (jstring)(*env)->CallObjectMethod(env, e->engine_obj, e->m_onScreens);
    char *json = from_jstring(env, jr); if (jr) (*env)->DeleteLocalRef(env, jr);
    JSValue v = parse_json(ctx, json?json:"[]"); free(json);
    if (JS_IsException(v)) { JS_FreeValue(ctx, JS_GetException(ctx)); return JS_NewArray(ctx); }
    return v;
}
static JSValue js_values(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    (void)this_val; Engine *e = get_engine(ctx);
    const char *id = (argc > 0 && !JS_IsUndefined(argv[0]) && !JS_IsNull(argv[0])) ? JS_ToCString(ctx, argv[0]) : NULL;
    char *json = call_string_string(e, e->m_onValues, id?id:""); if (id) JS_FreeCString(ctx, id);
    JSValue v = parse_json(ctx, json?json:"{}"); free(json);
    if (JS_IsException(v)) { JS_FreeValue(ctx, JS_GetException(ctx)); return JS_NewObject(ctx); }
    return v;
}
static JSValue js_emit(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    (void)this_val; Engine *e = get_engine(ctx);
    if (argc < 1) return JS_ThrowTypeError(ctx, "tux.emit expects (name, data)");
    char *name = js_to_cstring(ctx, argv[0]);
    char *data = (argc > 1) ? to_json(ctx, argv[1]) : dup_cstr("null");
    call_void_2strings(e, e->m_onEmit, name?name:"", data?data:"null"); free(name); free(data);
    return JS_UNDEFINED;
}

/* timers */
static void free_timer(JSContext *ctx, Timer *t) {
    if (!t) return;
    JS_FreeValue(ctx, t->func);
    for (int i=0;i<t->argc;i++) JS_FreeValue(ctx, t->argv[i]);
    free(t->argv); free(t);
}
static JSValue js_set_timeout(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv, int magic) {
    (void)this_val; Engine *e = get_engine(ctx);
    if (argc < 1 || !JS_IsFunction(ctx, argv[0])) return JS_ThrowTypeError(ctx, "setTimeout expects function");
    int ms = 0; if (argc > 1) JS_ToInt32(ctx, &ms, argv[1]); if (ms < 0) ms = 0;
    Timer *t = (Timer*)calloc(1,sizeof(Timer));
    t->id = ++e->next_timer_id;
    t->due_ms = now_ms() + ms;
    t->interval_ms = magic ? ms : 0;
    t->func = JS_DupValue(ctx, argv[0]);
    t->argc = argc > 2 ? argc - 2 : 0;
    if (t->argc > 0) { t->argv = (JSValue*)malloc(sizeof(JSValue)*t->argc); for(int i=0;i<t->argc;i++) t->argv[i]=JS_DupValue(ctx, argv[i+2]); }
    t->next = e->timers; e->timers = t;
    return JS_NewInt32(ctx, t->id);
}
static JSValue js_clear_timeout(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    (void)this_val; Engine *e = get_engine(ctx);
    int id=0; if (argc>0) JS_ToInt32(ctx,&id,argv[0]);
    Timer **pp=&e->timers; while(*pp){ if((*pp)->id==id){ Timer *d=*pp; *pp=d->next; free_timer(ctx,d); break;} pp=&(*pp)->next; }
    return JS_UNDEFINED;
}
static void pump_timers(Engine *e) {
    int64_t n = now_ms(); int fired = 1;
    while (fired) {
        fired = 0; Timer **pp = &e->timers;
        while (*pp) {
            Timer *t = *pp;
            if (t->due_ms <= n) {
                JSValue ret = JS_Call(e->ctx, t->func, JS_UNDEFINED, t->argc, t->argv);
                if (JS_IsException(ret)) { JS_FreeValue(e->ctx, ret); report_js_exception(e); }
                else JS_FreeValue(e->ctx, ret);
                n = now_ms();
                if (t->interval_ms > 0) { t->due_ms = n + t->interval_ms; pp = &t->next; }
                else { *pp = t->next; free_timer(e->ctx, t); fired = 1; break; }
            } else pp = &t->next;
        }
    }
}

/* SSH */
static JSValue js_ssh_keys(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    (void)this_val;(void)argc;(void)argv; Engine *e=get_engine(ctx);
    if(!has_permission(e,"ssh.connect")) return JS_NewArray(ctx);
    JNIEnv *env=get_env(e); if(!env) return JS_NewArray(ctx);
    jstring jr=(jstring)(*env)->CallObjectMethod(env,e->engine_obj,e->m_sshKeys);
    char *json=from_jstring(env,jr); if(jr)(*env)->DeleteLocalRef(env,jr);
    JSValue v=parse_json(ctx,json?json:"[]"); free(json);
    if(JS_IsException(v)){ JS_FreeValue(ctx,JS_GetException(ctx)); return JS_NewArray(ctx);} return v;
}
/* forward decl */
static JSValue js_shell_write(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv);
static JSValue js_shell_resize(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv);
static JSValue js_shell_close(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv);

static JSValue js_conn_exec(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    Engine *e=get_engine(ctx);
    if(!has_permission(e,"ssh.exec")) return reject_named(ctx,"PermissionError","permission 'ssh.exec' absente de l'en-tete tuxedo:permissions");
    JSValue idv = JS_GetPropertyStr(ctx, this_val, "_id"); char *connId = js_to_cstring(ctx, idv); JS_FreeValue(ctx, idv);
    char *cmd = argc>0 ? js_to_cstring(ctx, argv[0]) : dup_cstr("");
    char *opts = (argc>1 && JS_IsObject(argv[1])) ? to_json(ctx, argv[1]) : dup_cstr("{}");
    char *json = call_string_3strings(e,e->m_connExec, connId?connId:"", cmd?cmd:"", opts?opts:"{}");
    free(connId); free(cmd); free(opts);
    JSValue v=parse_json(ctx,json?json:"{\"ok\":false,\"stderr\":\"error\"}"); free(json);
    if(JS_IsException(v)){ JS_FreeValue(ctx,JS_GetException(ctx)); return JS_ThrowInternalError(ctx,"ssh exec failed"); }
    JSValue funcs[2]; JSValue promise = JS_NewPromiseCapability(ctx, funcs);
    JS_Call(ctx, funcs[0], JS_UNDEFINED, 1, &v);
    JS_FreeValue(ctx, funcs[0]); JS_FreeValue(ctx, funcs[1]); JS_FreeValue(ctx, v);
    return promise;
}
static JSValue js_conn_close(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    (void)argc;(void)argv; Engine *e=get_engine(ctx);
    JSValue idv = JS_GetPropertyStr(ctx, this_val, "_id"); char *connId = js_to_cstring(ctx,idv); JS_FreeValue(ctx,idv);
    call_void_string(e,e->m_connClose, connId?connId:""); free(connId); return JS_UNDEFINED;
}
static JSValue js_conn_shell(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    Engine *e=get_engine(ctx);
    if(!has_permission(e,"ssh.shell")) return reject_named(ctx,"PermissionError","permission 'ssh.shell' absente de l'en-tete tuxedo:permissions");
    JSValue idv = JS_GetPropertyStr(ctx, this_val, "_id"); char *connId = js_to_cstring(ctx,idv); JS_FreeValue(ctx,idv);
    char *opts = (argc>0 && JS_IsObject(argv[0])) ? to_json(ctx, argv[0]) : dup_cstr("{}");
    char *json = call_string_2strings(e,e->m_connShell, connId?connId:"", opts?opts:"{}");
    free(connId); free(opts);
    JSValue info = parse_json(ctx, json?json:"null"); free(json);
    JSValue funcs[2]; JSValue promise=JS_NewPromiseCapability(ctx,funcs);
    if(JS_IsException(info) || JS_IsNull(info) || !JS_IsObject(info)){
        if(JS_IsException(info)) JS_FreeValue(ctx,JS_GetException(ctx));
        JSValue err = JS_NewString(ctx,"shell failed");
        JS_Call(ctx,funcs[1],JS_UNDEFINED,1,&err); JS_FreeValue(ctx,err); JS_FreeValue(ctx,info);
    } else {
        JSValue obj = JS_NewObject(ctx);
        JSValue sid = JS_GetPropertyStr(ctx, info, "id");
        JS_SetPropertyStr(ctx, obj, "id", JS_DupValue(ctx, sid));
        JS_SetPropertyStr(ctx, obj, "_id", sid);
        JS_SetPropertyStr(ctx, obj, "write", JS_NewCFunction(ctx, js_shell_write, "write", 1));
        JS_SetPropertyStr(ctx, obj, "resize", JS_NewCFunction(ctx, js_shell_resize, "resize", 2));
        JS_SetPropertyStr(ctx, obj, "close", JS_NewCFunction(ctx, js_shell_close, "close", 0));
        JS_FreeValue(ctx, info);
        JS_Call(ctx,funcs[0],JS_UNDEFINED,1,&obj); JS_FreeValue(ctx,obj);
    }
    JS_FreeValue(ctx,funcs[0]); JS_FreeValue(ctx,funcs[1]);
    return promise;
}
static JSValue js_shell_write(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    Engine *e=get_engine(ctx); if(argc<1) return JS_UNDEFINED;
    if(!has_permission(e,"ssh.shell")) return JS_ThrowTypeError(ctx, "PermissionError: ssh.shell");
    JSValue idv=JS_GetPropertyStr(ctx,this_val,"_id"); char *id=js_to_cstring(ctx,idv); JS_FreeValue(ctx,idv);
    char *text=js_to_cstring(ctx,argv[0]);
    JNIEnv *env=get_env(e); if(env){ jstring ja=jstr(env,id?id:""); jstring jb=jstr(env,text?text:""); (*env)->CallVoidMethod(env,e->engine_obj,e->m_shellWrite,ja,jb); if(ja)(*env)->DeleteLocalRef(env,ja); if(jb)(*env)->DeleteLocalRef(env,jb); }
    free(id); free(text); return JS_UNDEFINED;
}
static JSValue js_shell_resize(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    Engine *e=get_engine(ctx);
    if(!has_permission(e,"ssh.shell")) return JS_ThrowTypeError(ctx, "PermissionError: ssh.shell");
    JSValue idv=JS_GetPropertyStr(ctx,this_val,"_id"); char *id=js_to_cstring(ctx,idv); JS_FreeValue(ctx,idv);
    int cols=80, rows=24; if(argc>0) JS_ToInt32(ctx,&cols,argv[0]); if(argc>1) JS_ToInt32(ctx,&rows,argv[1]);
    char cs[16], rs[16]; snprintf(cs,sizeof(cs),"%d",cols); snprintf(rs,sizeof(rs),"%d",rows);
    JNIEnv *env=get_env(e); if(env){ jstring ja=jstr(env,id?id:""); jstring jb=jstr(env,cs); jstring jc=jstr(env,rs); (*env)->CallVoidMethod(env,e->engine_obj,e->m_shellResize,ja,jb,jc); (*env)->DeleteLocalRef(env,ja); (*env)->DeleteLocalRef(env,jb); (*env)->DeleteLocalRef(env,jc); }
    free(id); return JS_UNDEFINED;
}
static JSValue js_shell_close(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    (void)argc;(void)argv; Engine *e=get_engine(ctx);
    JSValue idv=JS_GetPropertyStr(ctx,this_val,"_id"); char *id=js_to_cstring(ctx,idv); JS_FreeValue(ctx,idv);
    call_void_string(e,e->m_shellClose,id?id:""); free(id); return JS_UNDEFINED;
}

static JSValue js_ssh_connect(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    (void)this_val; Engine *e=get_engine(ctx);
    if(!has_permission(e,"ssh.connect")) return reject_named(ctx,"PermissionError","permission 'ssh.connect' absente de l'en-tete tuxedo:permissions");
    if(argc<1 || !JS_IsObject(argv[0])) return JS_ThrowTypeError(ctx,"ssh.connect expects (options)");
    char *opts = to_json(ctx, argv[0]);
    char *json = call_string_string(e,e->m_sshConnect, opts?opts:"{}");
    free(opts);
    JSValue info = parse_json(ctx, json?json:"null"); free(json);
    JSValue funcs[2]; JSValue promise=JS_NewPromiseCapability(ctx,funcs);
    if(JS_IsException(info) || JS_IsNull(info) || !JS_IsObject(info)) {
        if(JS_IsException(info)) JS_FreeValue(ctx,JS_GetException(ctx));
        JSValue err = JS_NewString(ctx, "ssh.connect failed");
        JS_Call(ctx,funcs[1],JS_UNDEFINED,1,&err); JS_FreeValue(ctx,err); JS_FreeValue(ctx,info);
    } else {
        JSValue errv = JS_GetPropertyStr(ctx, info, "error");
        if (JS_IsString(errv)) {
            const char *em = JS_ToCString(ctx, errv);
            JSValue err = JS_NewString(ctx, em?em:"ssh.connect failed"); if(em) JS_FreeCString(ctx, em);
            JS_Call(ctx,funcs[1],JS_UNDEFINED,1,&err); JS_FreeValue(ctx,err); JS_FreeValue(ctx,errv); JS_FreeValue(ctx,info);
        } else {
            JS_FreeValue(ctx, errv);
            JSValue obj = JS_NewObject(ctx);
            JSValue idv = JS_GetPropertyStr(ctx, info, "id");
            JS_SetPropertyStr(ctx, obj, "id", JS_DupValue(ctx,idv));
            JS_SetPropertyStr(ctx, obj, "_id", idv);
            JS_SetPropertyStr(ctx, obj, "connected", JS_GetPropertyStr(ctx, info, "connected"));
            JS_SetPropertyStr(ctx, obj, "host", JS_GetPropertyStr(ctx, info, "host"));
            JS_SetPropertyStr(ctx, obj, "port", JS_GetPropertyStr(ctx, info, "port"));
            JS_SetPropertyStr(ctx, obj, "user", JS_GetPropertyStr(ctx, info, "user"));
            JS_SetPropertyStr(ctx, obj, "auth", JS_GetPropertyStr(ctx, info, "auth"));
            JS_SetPropertyStr(ctx, obj, "keyId", JS_GetPropertyStr(ctx, info, "keyId"));
            JS_SetPropertyStr(ctx, obj, "exec", JS_NewCFunction(ctx, js_conn_exec, "exec", 2));
            JS_SetPropertyStr(ctx, obj, "shell", JS_NewCFunction(ctx, js_conn_shell, "shell", 1));
            JS_SetPropertyStr(ctx, obj, "close", JS_NewCFunction(ctx, js_conn_close, "close", 0));
            JS_FreeValue(ctx, info);
            JS_Call(ctx,funcs[0],JS_UNDEFINED,1,&obj); JS_FreeValue(ctx,obj);
        }
    }
    JS_FreeValue(ctx,funcs[0]); JS_FreeValue(ctx,funcs[1]);
    return promise;
}

static JSValue js_throw_named(JSContext *ctx, const char *name, const char *message) {
    JSValue err = JS_NewError(ctx);
    JS_SetPropertyStr(ctx, err, "name", JS_NewString(ctx, name ? name : "Error"));
    JS_SetPropertyStr(ctx, err, "message", JS_NewString(ctx, message ? message : "error"));
    return JS_Throw(ctx, err);
}

static JSValue js_net_wake_on_lan(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    (void)this_val; Engine *e = get_engine(ctx);
    if (!has_permission(e, "net.wol")) return js_throw_named(ctx, "PermissionError", "permission 'net.wol' absente de l'en-tete tuxedo:permissions");
    if (argc < 1 || !JS_IsString(argv[0])) return JS_ThrowTypeError(ctx, "wakeOnLan expects (mac, options?)");
    char *mac = js_to_cstring(ctx, argv[0]);
    char *opts = (argc > 1 && JS_IsObject(argv[1])) ? to_json(ctx, argv[1]) : dup_cstr("{}");
    char *json = call_string_2strings(e, e->m_wolSend, mac ? mac : "", opts ? opts : "{}");
    free(mac); free(opts);
    JSValue v = parse_json(ctx, json ? json : "null"); free(json);
    if (JS_IsException(v)) { JS_FreeValue(ctx, JS_GetException(ctx)); return JS_ThrowInternalError(ctx, "wakeOnLan failed"); }
    JSValue errv = JS_GetPropertyStr(ctx, v, "error");
    if (JS_IsString(errv)) {
        const char *em = JS_ToCString(ctx, errv);
        JSValue ret = js_throw_named(ctx, "WolError", em ? em : "Wake-on-LAN failed");
        if (em) JS_FreeCString(ctx, em);
        JS_FreeValue(ctx, errv); JS_FreeValue(ctx, v);
        return ret;
    }
    JS_FreeValue(ctx, errv);
    return v;
}

static JSValue js_net_interfaces(JSContext *ctx, JSValueConst this_val, int argc, JSValueConst *argv) {
    (void)this_val; (void)argc; (void)argv;
    Engine *e = get_engine(ctx);
    if (!e || !has_permission(e, "net.wol")) return JS_NewArray(ctx);
    JNIEnv *env = get_env(e); if (!env) return JS_NewArray(ctx);
    jstring jr = (jstring)(*env)->CallObjectMethod(env, e->engine_obj, e->m_netInterfaces);
    char *json = from_jstring(env, jr); if (jr) (*env)->DeleteLocalRef(env, jr);
    JSValue v = parse_json(ctx, json ? json : "[]"); free(json);
    if (JS_IsException(v)) { JS_FreeValue(ctx, JS_GetException(ctx)); return JS_NewArray(ctx); }
    return v;
}

/* ---- context setup ---- */
static void install_api(Engine *e) {
    JSContext *ctx = e->ctx;
    JSValue global = JS_GetGlobalObject(ctx);
    JSValue tux = JS_NewObject(ctx);
    JSValue ui = JS_NewObject(ctx);
    JSValue ssh = JS_NewObject(ctx);
    JSValue net = JS_NewObject(ctx);

    JS_SetPropertyStr(ctx, tux, "log", JS_NewCFunction(ctx, js_log, "log", 2));
    JS_SetPropertyStr(ctx, tux, "clearLog", JS_NewCFunction(ctx, js_clear_log, "clearLog", 0));
    JS_SetPropertyStr(ctx, tux, "exit", JS_NewCFunction(ctx, js_exit, "exit", 1));
    JS_SetPropertyStr(ctx, tux, "render", JS_NewCFunction(ctx, js_render, "render", 2));
    JS_SetPropertyStr(ctx, tux, "update", JS_NewCFunction(ctx, js_update, "update", 2));
    JS_SetPropertyStr(ctx, tux, "setWidget", JS_NewCFunction(ctx, js_set_widget, "setWidget", 3));
    JS_SetPropertyStr(ctx, tux, "renderScreen", JS_NewCFunction(ctx, js_render_screen, "renderScreen", 1));
    JS_SetPropertyStr(ctx, tux, "clear", JS_NewCFunction(ctx, js_clear, "clear", 1));
    JS_SetPropertyStr(ctx, tux, "screens", JS_NewCFunction(ctx, js_screens, "screens", 0));
    JS_SetPropertyStr(ctx, tux, "values", JS_NewCFunction(ctx, js_values, "values", 1));
    JS_SetPropertyStr(ctx, tux, "emit", JS_NewCFunction(ctx, js_emit, "emit", 2));
    JS_SetPropertyStr(ctx, tux, "setTimeout", JS_NewCFunctionMagic(ctx, js_set_timeout, "setTimeout", 2, JS_CFUNC_generic_magic, 0));
    JS_SetPropertyStr(ctx, tux, "clearTimeout", JS_NewCFunction(ctx, js_clear_timeout, "clearTimeout", 1));
    JS_SetPropertyStr(ctx, tux, "setInterval", JS_NewCFunctionMagic(ctx, js_set_timeout, "setInterval", 2, JS_CFUNC_generic_magic, 1));
    JS_SetPropertyStr(ctx, tux, "clearInterval", JS_NewCFunction(ctx, js_clear_timeout, "clearInterval", 1));

    JS_SetPropertyStr(ctx, ui, "render", JS_NewCFunction(ctx, js_render, "render", 2));
    JS_SetPropertyStr(ctx, ui, "update", JS_NewCFunction(ctx, js_update, "update", 2));
    JS_SetPropertyStr(ctx, ui, "setWidget", JS_NewCFunction(ctx, js_set_widget, "setWidget", 3));
    JS_SetPropertyStr(ctx, ui, "renderScreen", JS_NewCFunction(ctx, js_render_screen, "renderScreen", 1));
    JS_SetPropertyStr(ctx, ui, "clear", JS_NewCFunction(ctx, js_clear, "clear", 1));
    JS_SetPropertyStr(ctx, ui, "screens", JS_NewCFunction(ctx, js_screens, "screens", 0));
    JS_SetPropertyStr(ctx, ui, "values", JS_NewCFunction(ctx, js_values, "values", 1));
    JS_SetPropertyStr(ctx, tux, "ui", ui);

    JSValue console = JS_NewObject(ctx);
    JS_SetPropertyStr(ctx, console, "log", JS_NewCFunction(ctx, js_console_log, "log", 1));
    JS_SetPropertyStr(ctx, console, "info", JS_NewCFunction(ctx, js_console_info, "info", 1));
    JS_SetPropertyStr(ctx, console, "warn", JS_NewCFunction(ctx, js_console_warn, "warn", 1));
    JS_SetPropertyStr(ctx, console, "error", JS_NewCFunction(ctx, js_console_error, "error", 1));
    JS_SetPropertyStr(ctx, console, "debug", JS_NewCFunction(ctx, js_console_debug, "debug", 1));
    JS_SetPropertyStr(ctx, console, "clear", JS_NewCFunction(ctx, js_clear_log, "clear", 0));
    JS_SetPropertyStr(ctx, global, "console", console);

    JS_SetPropertyStr(ctx, ssh, "keys", JS_NewCFunction(ctx, js_ssh_keys, "keys", 0));
    JS_SetPropertyStr(ctx, ssh, "connect", JS_NewCFunction(ctx, js_ssh_connect, "connect", 2));
    JS_SetPropertyStr(ctx, tux, "ssh", ssh);

    JS_SetPropertyStr(ctx, net, "wakeOnLan", JS_NewCFunction(ctx, js_net_wake_on_lan, "wakeOnLan", 2));
    JS_SetPropertyStr(ctx, net, "interfaces", JS_NewCFunction(ctx, js_net_interfaces, "interfaces", 0));
    JS_SetPropertyStr(ctx, tux, "net", net);

    JS_SetPropertyStr(ctx, global, "tux", tux);
    JS_SetPropertyStr(ctx, global, "setTimeout", JS_NewCFunctionMagic(ctx, js_set_timeout, "setTimeout", 2, JS_CFUNC_generic_magic, 0));
    JS_SetPropertyStr(ctx, global, "clearTimeout", JS_NewCFunction(ctx, js_clear_timeout, "clearTimeout", 1));
    JS_SetPropertyStr(ctx, global, "setInterval", JS_NewCFunctionMagic(ctx, js_set_timeout, "setInterval", 2, JS_CFUNC_generic_magic, 1));
    JS_SetPropertyStr(ctx, global, "clearInterval", JS_NewCFunction(ctx, js_clear_timeout, "clearInterval", 1));
    JS_FreeValue(ctx, global);
}

static void set_platform(Engine *e, int w, int h, const char *lang, int json5) {
    JSContext *ctx = e->ctx;
    JSValue global = JS_GetGlobalObject(ctx);
    JSValue tux = JS_GetPropertyStr(ctx, global, "tux");
    JSValue p = JS_NewObject(ctx);
    JS_SetPropertyStr(ctx, p, "name", JS_NewString(ctx, "android"));
    JS_SetPropertyStr(ctx, p, "os", JS_NewString(ctx, "android"));
    JS_SetPropertyStr(ctx, p, "arch", JS_NewString(ctx, "android"));
    JS_SetPropertyStr(ctx, p, "api", JS_NewInt32(ctx, 1));
    JS_SetPropertyStr(ctx, p, "width", JS_NewInt32(ctx, w));
    JS_SetPropertyStr(ctx, p, "height", JS_NewInt32(ctx, h));
    const char *bp = (w < 480) ? "xs" : (w < 768) ? "sm" : (w < 1024) ? "md" : (w < 1280) ? "lg" : "xl";
    JS_SetPropertyStr(ctx, p, "breakpoint", JS_NewString(ctx, bp));
    JS_SetPropertyStr(ctx, p, "density", JS_NewString(ctx, "normal"));
    JS_SetPropertyStr(ctx, p, "language", JS_NewString(ctx, lang?lang:"en"));
    JS_SetPropertyStr(ctx, p, "json5", JS_NewBool(ctx, json5));
    JS_SetPropertyStr(ctx, tux, "platform", p);
    JS_FreeValue(ctx, tux);
    JS_FreeValue(ctx, global);
}

/* ---- JNI ---- */
static jmethodID must_method(JNIEnv *env, jclass cls, const char *name, const char *sig) {
    jmethodID m = (*env)->GetMethodID(env, cls, name, sig);
    if (!m) LOGE("Missing method %s %s", name, sig);
    return m;
}

JNIEXPORT jlong JNICALL Java_org_tuxjs_engine_JsEngine_nativeCreate(JNIEnv *env, jobject thiz) {
    Engine *e = (Engine*)calloc(1, sizeof(Engine));
    if (!e) return 0;
    (*env)->GetJavaVM(env, &e->vm);
    e->engine_obj = (*env)->NewGlobalRef(env, thiz);
    jclass cls = (*env)->GetObjectClass(env, thiz);
    e->m_onLog = must_method(env, cls, "onLog", "(Ljava/lang/String;Ljava/lang/String;)V");
    e->m_onRender = must_method(env, cls, "onRender", "(Ljava/lang/String;)Ljava/lang/String;");
    e->m_onUpdate = must_method(env, cls, "onUpdate", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;");
    e->m_onSetWidget = must_method(env, cls, "onSetWidget", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;");
    e->m_onRenderScreen = must_method(env, cls, "onRenderScreen", "(Ljava/lang/String;)V");
    e->m_onClear = must_method(env, cls, "onClear", "(Ljava/lang/String;)V");
    e->m_onClearLog = must_method(env, cls, "onClearLog", "()V");
    e->m_onScreens = must_method(env, cls, "onScreens", "()Ljava/lang/String;");
    e->m_onValues = must_method(env, cls, "onValues", "(Ljava/lang/String;)Ljava/lang/String;");
    e->m_onEmit = must_method(env, cls, "onEmit", "(Ljava/lang/String;Ljava/lang/String;)V");
    e->m_onExit = must_method(env, cls, "onExit", "(Ljava/lang/String;)V");
    e->m_sshKeys = must_method(env, cls, "sshKeysJson", "()Ljava/lang/String;");
    e->m_sshConnect = must_method(env, cls, "sshConnect", "(Ljava/lang/String;)Ljava/lang/String;");
    e->m_wolSend = must_method(env, cls, "wolSend", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;");
    e->m_netInterfaces = must_method(env, cls, "netInterfacesJson", "()Ljava/lang/String;");
    e->m_connExec = must_method(env, cls, "sshExec", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;");
    e->m_connShell = must_method(env, cls, "sshShellOpen", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;");
    e->m_connClose = must_method(env, cls, "sshClose", "(Ljava/lang/String;)V");
    e->m_shellWrite = must_method(env, cls, "sshShellWrite", "(Ljava/lang/String;Ljava/lang/String;)V");
    e->m_shellResize = must_method(env, cls, "sshShellResize", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V");
    e->m_shellClose = must_method(env, cls, "sshShellClose", "(Ljava/lang/String;)V");
    (*env)->DeleteLocalRef(env, cls);

    e->rt = JS_NewRuntime();
    if (!e->rt) { (*env)->DeleteGlobalRef(env, e->engine_obj); free(e); return 0; }
    JS_SetMemoryLimit(e->rt, 64 * 1024 * 1024);
    e->ctx = JS_NewContext(e->rt);
    if (!e->ctx) { JS_FreeRuntime(e->rt); (*env)->DeleteGlobalRef(env, e->engine_obj); free(e); return 0; }
    JS_SetContextOpaque(e->ctx, e);
    install_api(e);
    set_platform(e, 360, 640, "en", 0);
    LOGI("QuickJS engine created");
    return (jlong)(intptr_t)e;
}

JNIEXPORT void JNICALL Java_org_tuxjs_engine_JsEngine_nativeDestroy(JNIEnv *env, jobject thiz, jlong ptr) {
    (void)thiz;
    Engine *e = (Engine*)(intptr_t)ptr; if (!e) return;
    /* free timers while context is still valid */
    Timer *t = e->timers;
    while (t) {
        Timer *n = t->next;
        if (e->ctx) {
            JS_FreeValue(e->ctx, t->func);
            for (int i = 0; i < t->argc; i++) JS_FreeValue(e->ctx, t->argv[i]);
        }
        free(t->argv);
        free(t);
        t = n;
    }
    e->timers = NULL;
    free_permissions(e);
    if (e->ctx) { JS_FreeContext(e->ctx); e->ctx = NULL; }
    if (e->rt) { JS_FreeRuntime(e->rt); e->rt = NULL; }
    if (e->engine_obj) { (*env)->DeleteGlobalRef(env, e->engine_obj); e->engine_obj = NULL; }
    free(e);
}

JNIEXPORT jstring JNICALL Java_org_tuxjs_engine_JsEngine_nativeEval(JNIEnv *env, jobject thiz, jlong ptr, jstring source, jstring filename) {
    (void)thiz; Engine *e = (Engine*)(intptr_t)ptr; if (!e || !e->ctx) return jstr(env, "engine not ready");
    const char *src = (*env)->GetStringUTFChars(env, source, NULL);
    const char *fn = (*env)->GetStringUTFChars(env, filename, NULL);
    JSValue val = JS_Eval(e->ctx, src, strlen(src), fn?fn:"script.js", JS_EVAL_TYPE_GLOBAL);
    (*env)->ReleaseStringUTFChars(env, source, src);
    (*env)->ReleaseStringUTFChars(env, filename, fn);
    if (JS_IsException(val)) {
        JSValue ex = JS_GetException(e->ctx);
        char *msg = js_to_cstring(e->ctx, ex);
        JSValue stack = JS_GetPropertyStr(e->ctx, ex, "stack");
        char *st = JS_IsUndefined(stack)?NULL:js_to_cstring(e->ctx, stack);
        char buf[8192]; if (st&&*st) snprintf(buf,sizeof(buf),"%s\n%s", msg?msg:"error", st); else snprintf(buf,sizeof(buf),"%s", msg?msg:"error");
        free(msg); free(st); JS_FreeValue(e->ctx, stack); JS_FreeValue(e->ctx, ex);
        JS_FreeValue(e->ctx, val);
        return jstr(env, buf);
    }
    JS_FreeValue(e->ctx, val);
    return NULL;
}

JNIEXPORT void JNICALL Java_org_tuxjs_engine_JsEngine_nativePump(JNIEnv *env, jobject thiz, jlong ptr) {
    (void)env; (void)thiz; Engine *e = (Engine*)(intptr_t)ptr; if (!e || !e->ctx) return;
    JSContext *ctx1; int err;
    for (;;) {
        err = JS_ExecutePendingJob(e->rt, &ctx1);
        if (err <= 0) { if (err < 0) report_js_exception(e); break; }
    }
    pump_timers(e);
    for (;;) {
        err = JS_ExecutePendingJob(e->rt, &ctx1);
        if (err <= 0) { if (err < 0) report_js_exception(e); break; }
    }
}

JNIEXPORT void JNICALL Java_org_tuxjs_engine_JsEngine_nativeSetPlatform(JNIEnv *env, jobject thiz, jlong ptr, jint w, jint h, jstring lang, jboolean json5) {
    (void)thiz; Engine *e = (Engine*)(intptr_t)ptr; if (!e || !e->ctx) return;
    const char *l = (*env)->GetStringUTFChars(env, lang, NULL);
    set_platform(e, w, h, l?l:"en", json5 ? 1 : 0);
    if (l) (*env)->ReleaseStringUTFChars(env, lang, l);
}

JNIEXPORT void JNICALL Java_org_tuxjs_engine_JsEngine_nativeSetPermissions(JNIEnv *env, jobject thiz, jlong ptr, jstring permissionsJson) {
    (void)thiz; Engine *e = (Engine*)(intptr_t)ptr; if (!e || !e->ctx) return;
    char *json = from_jstring(env, permissionsJson);
    set_permissions_json(e, json ? json : "[]");
    free(json);
}

JNIEXPORT void JNICALL Java_org_tuxjs_engine_JsEngine_nativeDispatch(JNIEnv *env, jobject thiz, jlong ptr, jstring screenId, jstring handlerJson, jstring eventJson, jstring valuesJson) {
    (void)thiz; Engine *e = (Engine*)(intptr_t)ptr; if (!e || !e->ctx) return;
    const char *sid = (*env)->GetStringUTFChars(env, screenId, NULL);
    const char *hjson = (*env)->GetStringUTFChars(env, handlerJson, NULL);
    const char *ejson = (*env)->GetStringUTFChars(env, eventJson, NULL);
    const char *vjson = (*env)->GetStringUTFChars(env, valuesJson, NULL);

    JSValue handler = parse_json(e->ctx, hjson);
    JSValue event = parse_json(e->ctx, ejson);
    JSValue values = parse_json(e->ctx, vjson);
    if (JS_IsException(handler) || JS_IsException(event) || JS_IsException(values)) {
        if (JS_IsException(handler)) JS_FreeValue(e->ctx, JS_GetException(e->ctx));
        if (JS_IsException(event)) JS_FreeValue(e->ctx, JS_GetException(e->ctx));
        if (JS_IsException(values)) JS_FreeValue(e->ctx, JS_GetException(e->ctx));
        JS_FreeValue(e->ctx, handler); JS_FreeValue(e->ctx, event); JS_FreeValue(e->ctx, values);
        (*env)->ReleaseStringUTFChars(env, screenId, sid);
        (*env)->ReleaseStringUTFChars(env, handlerJson, hjson);
        (*env)->ReleaseStringUTFChars(env, eventJson, ejson);
        (*env)->ReleaseStringUTFChars(env, valuesJson, vjson);
        return;
    }

    JSValue codeV = JS_GetPropertyStr(e->ctx, handler, "code");
    JSValue callV = JS_GetPropertyStr(e->ctx, handler, "call");
    const char *code = JS_IsString(codeV) ? JS_ToCString(e->ctx, codeV) : NULL;
    const char *call = JS_IsString(callV) ? JS_ToCString(e->ctx, callV) : NULL;

    /* Build ctx object */
    JSValue global = JS_GetGlobalObject(e->ctx);
    JSValue tux = JS_GetPropertyStr(e->ctx, global, "tux");
    JSValue ctxObj = JS_NewObject(e->ctx);
    JS_SetPropertyStr(e->ctx, ctxObj, "screen", JS_NewString(e->ctx, sid?sid:""));
    JS_SetPropertyStr(e->ctx, ctxObj, "event", JS_DupValue(e->ctx, event));
    JS_SetPropertyStr(e->ctx, ctxObj, "state", JS_GetPropertyStr(e->ctx, event, "state")); /* may be undefined */
    JS_SetPropertyStr(e->ctx, ctxObj, "values", JS_DupValue(e->ctx, values));
    /* expose helpers */
    JS_SetPropertyStr(e->ctx, ctxObj, "render", JS_GetPropertyStr(e->ctx, tux, "render"));
    JS_SetPropertyStr(e->ctx, ctxObj, "update", JS_GetPropertyStr(e->ctx, tux, "update"));
    JS_SetPropertyStr(e->ctx, ctxObj, "setWidget", JS_GetPropertyStr(e->ctx, tux, "setWidget"));
    JS_SetPropertyStr(e->ctx, ctxObj, "log", JS_GetPropertyStr(e->ctx, tux, "log"));
    JS_SetPropertyStr(e->ctx, ctxObj, "emit", JS_GetPropertyStr(e->ctx, tux, "emit"));

    JSValue ret = JS_UNDEFINED;
    if (call && *call) {
        JSValue fn = JS_GetPropertyStr(e->ctx, global, call);
        if (JS_IsFunction(e->ctx, fn)) {
            JSValue args[1] = { ctxObj };
            ret = JS_Call(e->ctx, fn, global, 1, args);
        } else {
            /* try evaluating call as expression */
            JS_FreeValue(e->ctx, fn);
            char expr[1024]; snprintf(expr, sizeof(expr), "(typeof %s==='function')", call);
            JSValue check = JS_Eval(e->ctx, expr, strlen(expr), "<call>", JS_EVAL_TYPE_GLOBAL);
            JS_FreeValue(e->ctx, check);
            ret = JS_UNDEFINED;
        }
        JS_FreeValue(e->ctx, fn);
    } else if (code && *code) {
        /* evaluate code with ctx in scope */
        JS_SetPropertyStr(e->ctx, global, "__tux_ctx", JS_DupValue(e->ctx, ctxObj));
        char *wrapped = NULL;
        size_t n = strlen(code) + 128;
        wrapped = (char*)malloc(n);
        snprintf(wrapped, n, "(function(ctx){\n%s\n})(globalThis.__tux_ctx)", code);
        ret = JS_Eval(e->ctx, wrapped, strlen(wrapped), "<handler>", JS_EVAL_TYPE_GLOBAL);
        free(wrapped);
        /* cleanup */
        JSAtom atom = JS_NewAtom(e->ctx, "__tux_ctx");
        JS_DeleteProperty(e->ctx, global, atom, 0);
        JS_FreeAtom(e->ctx, atom);
    }

    if (JS_IsException(ret)) { JS_FreeValue(e->ctx, ret); report_js_exception(e); }
    else JS_FreeValue(e->ctx, ret);

    JS_FreeValue(e->ctx, ctxObj);
    JS_FreeValue(e->ctx, tux);
    JS_FreeValue(e->ctx, global);
    JS_FreeValue(e->ctx, handler); JS_FreeValue(e->ctx, event); JS_FreeValue(e->ctx, values);
    if (code) JS_FreeCString(e->ctx, code);
    if (call) JS_FreeCString(e->ctx, call);

    (*env)->ReleaseStringUTFChars(env, screenId, sid);
    (*env)->ReleaseStringUTFChars(env, handlerJson, hjson);
    (*env)->ReleaseStringUTFChars(env, eventJson, ejson);
    (*env)->ReleaseStringUTFChars(env, valuesJson, vjson);
}

JNIEXPORT jboolean JNICALL Java_org_tuxjs_engine_JsEngine_nativeIsExitRequested(JNIEnv *env, jobject thiz, jlong ptr) {
    (void)env; (void)thiz; Engine *e = (Engine*)(intptr_t)ptr; if (!e) return JNI_FALSE; return e->exit_requested ? JNI_TRUE : JNI_FALSE;
}






