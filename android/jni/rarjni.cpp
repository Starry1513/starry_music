// 群星音乐 · rar 解压（RARLAB 官方 unrar 源码的 DLL 接口，只解压）
// 只解音频文件；文件名自己转 UTF-8 再写，不依赖系统 locale；数据走 RAR_TEST 回调写出，顺便校验 CRC
#include <jni.h>
#include <string>
#include <vector>
#include <stdio.h>
#include <string.h>
#include <sys/stat.h>
#include <errno.h>
#define _UNIX
#include "dll.hpp"

struct Ctx { FILE *out; std::vector<wchar_t> pw; bool hasPw; bool askedPw; };

static std::string w2u(const wchar_t *w) {   // UTF-32 → UTF-8
  std::string o;
  for (; *w; w++) { unsigned c = (unsigned)*w;
    if (c < 0x80) o += (char)c;
    else if (c < 0x800) { o += (char)(0xC0 | (c >> 6)); o += (char)(0x80 | (c & 0x3F)); }
    else if (c < 0x10000) { o += (char)(0xE0 | (c >> 12)); o += (char)(0x80 | ((c >> 6) & 0x3F)); o += (char)(0x80 | (c & 0x3F)); }
    else { o += (char)(0xF0 | (c >> 18)); o += (char)(0x80 | ((c >> 12) & 0x3F)); o += (char)(0x80 | ((c >> 6) & 0x3F)); o += (char)(0x80 | (c & 0x3F)); } }
  return o;
}
static std::vector<wchar_t> j2w(JNIEnv *env, jstring s) {   // Java UTF-16 → UTF-32
  std::vector<wchar_t> o; if (!s) { o.push_back(0); return o; }
  const jchar *c = env->GetStringChars(s, 0); jsize n = env->GetStringLength(s);
  for (jsize i = 0; i < n; i++) { unsigned u = c[i];
    if (u >= 0xD800 && u < 0xDC00 && i + 1 < n && c[i + 1] >= 0xDC00 && c[i + 1] < 0xE000) { u = 0x10000 + ((u - 0xD800) << 10) + (c[i + 1] - 0xDC00); i++; }
    o.push_back((wchar_t)u); }
  env->ReleaseStringChars(s, c); o.push_back(0); return o;
}
static std::string j2u(JNIEnv *env, jstring s) { const char *c = env->GetStringUTFChars(s, 0); std::string o(c); env->ReleaseStringUTFChars(s, c); return o; }

static int CALLBACK cb(UINT msg, LPARAM user, LPARAM p1, LPARAM p2) {
  Ctx *x = (Ctx *)user;
  if (msg == UCM_PROCESSDATA) { if (x->out && fwrite((void *)p1, 1, (size_t)p2, x->out) != (size_t)p2) return -1; return 1; }
  if (msg == UCM_NEEDPASSWORDW) { x->askedPw = true; if (!x->hasPw) return -1; wchar_t *d = (wchar_t *)p1; size_t n = (size_t)p2; size_t k = 0; for (; k + 1 < n && x->pw[k]; k++) d[k] = x->pw[k]; d[k] = 0; return 1; }
  if (msg == UCM_NEEDPASSWORD) { x->askedPw = true; return -1; }
  return 0;
}
static bool isAudio(const std::string &n) {
#ifdef RARJNI_ALL
  return true;   // 只给电脑上的测试用
#endif
  size_t d = n.rfind('.'); if (d == std::string::npos) return false; std::string e = n.substr(d + 1);
  for (auto &ch : e) ch = (char)tolower(ch);
  static const char *A[] = { "flac","mp3","m4a","ogg","opus","wav","aac","ape","aif","aiff","dsf","dff","wma","alac", 0 };
  for (int i = 0; A[i]; i++) if (e == A[i]) return true; return false;
}
static void mkdirs(const std::string &p) { for (size_t i = 1; i < p.size(); i++) if (p[i] == '/') { std::string s = p.substr(0, i); mkdir(s.c_str(), 0755); } }

// 返回：0 成功；22 要密码 / 24 密码不对；其他是 unrar 的错误码。count[0] = 解出了几个文件
extern "C" JNIEXPORT jint JNICALL Java_com_starry_music_Rar_extract(JNIEnv *env, jclass, jstring arc, jstring dest, jstring pw, jintArray count) {
  Ctx x; x.out = 0; x.hasPw = pw != 0; x.askedPw = false; if (pw) x.pw = j2w(env, pw);
  std::string a = j2u(env, arc), out = j2u(env, dest); if (!out.empty() && out.back() != '/') out += '/';
  RAROpenArchiveDataEx od; memset(&od, 0, sizeof od);
  od.ArcName = (char *)a.c_str(); od.OpenMode = RAR_OM_EXTRACT; od.Callback = cb; od.UserData = (LPARAM)&x;
  HANDLE h = RAROpenArchiveEx(&od);
  if (!h || od.OpenResult) return od.OpenResult ? (jint)od.OpenResult : ERAR_EOPEN;
  if (pw) { std::string p = j2u(env, pw); RARSetPassword(h, (char *)p.c_str()); }
  RARHeaderDataEx hd; int r, n = 0, rc = 0;
  while ((memset(&hd, 0, sizeof hd), r = RARReadHeaderEx(h, &hd)) == 0) {   // 结构里有指针（RedirName 等），每次清零，否则会往乱地址写
    std::string name = w2u(hd.FileNameW); for (auto &ch : name) if (ch == '\\') ch = '/';
    bool want = !(hd.Flags & RHDF_DIRECTORY) && isAudio(name) && name.find("../") == std::string::npos && name.find("__MACOSX") == std::string::npos && name[0] != '/';
    if (!want) { int pr = RARProcessFile(h, RAR_SKIP, 0, 0); if (pr) { rc = pr; break; } continue; }
    std::string f = out + name; mkdirs(f);
    x.out = fopen(f.c_str(), "wb"); if (!x.out) { rc = ERAR_ECREATE; break; }
    int pr = RARProcessFile(h, RAR_TEST, 0, 0);
    fclose(x.out); x.out = 0;
    if (pr) { remove(f.c_str()); rc = pr; break; }
    n++;
  }
  if (!rc && r != ERAR_END_ARCHIVE) rc = r;
  RARCloseArchive(h);
  if ((rc == ERAR_BAD_DATA || rc == ERAR_UNKNOWN) && x.askedPw && x.hasPw) rc = ERAR_BAD_PASSWORD;   // 老格式密码错了只会报数据错误
  if (rc == ERAR_MISSING_PASSWORD && x.hasPw) rc = ERAR_BAD_PASSWORD;
  jint c = n; env->SetIntArrayRegion(count, 0, 1, &c);
  return rc;
}
