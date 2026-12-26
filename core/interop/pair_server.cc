// Lado `adbd` del emparejamiento escrito con BoringSSL, la misma biblioteca que
// usa Android. Sirve para comprobar que el SPAKE2 en Rust es compatible.
//
//   pair_server <puerto> <código>
//
// Imprime la clave pública recibida y responde con un GUID de prueba.
#include <arpa/inet.h>
#include <netinet/in.h>
#include <openssl/aead.h>
#include <openssl/curve25519.h>
#include <openssl/evp.h>
#include <openssl/hkdf.h>
#include <openssl/rsa.h>
#include <openssl/ssl.h>
#include <openssl/x509.h>
#include <sys/socket.h>
#include <unistd.h>

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

static void die(const char *m) { fprintf(stderr, "fallo: %s\n", m); exit(1); }
static void readn(SSL *s, uint8_t *p, size_t n) {
  while (n) { int r = SSL_read(s, p, n); if (r <= 0) die("lectura"); p += r; n -= r; }
}
static void sendp(SSL *s, uint8_t type, const std::vector<uint8_t> &d) {
  std::vector<uint8_t> o{1, type, uint8_t(d.size() >> 24), uint8_t(d.size() >> 16), uint8_t(d.size() >> 8), uint8_t(d.size())};
  o.insert(o.end(), d.begin(), d.end());
  if (SSL_write(s, o.data(), o.size()) != (int)o.size()) die("escritura");
}
static std::vector<uint8_t> recvp(SSL *s, uint8_t type) {
  uint8_t h[6]; readn(s, h, 6);
  if (h[0] != 1 || h[1] != type) die("cabecera");
  std::vector<uint8_t> d(h[2] << 24 | h[3] << 16 | h[4] << 8 | h[5]);
  readn(s, d.data(), d.size());
  return d;
}

int main(int, char **argv) {
  EVP_PKEY *pkey = EVP_PKEY_new();
  RSA *rsa = RSA_new(); BIGNUM *e = BN_new(); BN_set_word(e, RSA_F4);
  RSA_generate_key_ex(rsa, 2048, e, nullptr); EVP_PKEY_assign_RSA(pkey, rsa);
  X509 *x = X509_new(); X509_set_version(x, 2);
  ASN1_INTEGER_set(X509_get_serialNumber(x), 1);
  X509_gmtime_adj(X509_get_notBefore(x), 0); X509_gmtime_adj(X509_get_notAfter(x), 86400);
  X509_set_pubkey(x, pkey); X509_sign(x, pkey, EVP_sha256());

  SSL_CTX *ctx = SSL_CTX_new(TLS_method());
  SSL_CTX_set_min_proto_version(ctx, TLS1_3_VERSION);
  SSL_CTX_use_certificate(ctx, x); SSL_CTX_use_PrivateKey(ctx, pkey);
  SSL_CTX_set_verify(ctx, SSL_VERIFY_PEER | SSL_VERIFY_FAIL_IF_NO_PEER_CERT, nullptr);
  SSL_CTX_set_cert_verify_callback(ctx, [](X509_STORE_CTX *, void *) { return 1; }, nullptr);

  int l = socket(AF_INET, SOCK_STREAM, 0), one = 1;
  setsockopt(l, SOL_SOCKET, SO_REUSEADDR, &one, sizeof one);
  sockaddr_in a{}; a.sin_family = AF_INET; a.sin_port = htons(atoi(argv[1])); a.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
  if (bind(l, (sockaddr *)&a, sizeof a) || listen(l, 1)) die("puerto");
  puts("listo"); fflush(stdout);
  int c = accept(l, nullptr, nullptr);
  SSL *s = SSL_new(ctx); SSL_set_fd(s, c);
  if (SSL_accept(s) != 1) die("TLS");

  uint8_t exported[64];
  SSL_export_keying_material(s, exported, 64, "adb-label", sizeof("adb-label"), nullptr, 0, 0);
  std::vector<uint8_t> pw(argv[2], argv[2] + strlen(argv[2]));
  pw.insert(pw.end(), exported, exported + 64);

  static const uint8_t cn[] = "adb pair client", sn[] = "adb pair server";
  SPAKE2_CTX *sp = SPAKE2_CTX_new(spake2_role_bob, sn, sizeof sn, cn, sizeof cn);
  std::vector<uint8_t> msg(SPAKE2_MAX_MSG_SIZE); size_t n;
  if (!SPAKE2_generate_msg(sp, msg.data(), &n, msg.size(), pw.data(), pw.size())) die("SPAKE2");
  msg.resize(n); sendp(s, 0, msg);
  auto theirs = recvp(s, 0);
  uint8_t km[SPAKE2_MAX_KEY_SIZE]; size_t kn;
  if (!SPAKE2_process_msg(sp, km, &kn, sizeof km, theirs.data(), theirs.size())) die("SPAKE2 mensaje");
  uint8_t key[16]; static const char info[] = "adb pairing_auth aes-128-gcm key";
  HKDF(key, 16, EVP_sha256(), km, kn, nullptr, 0, (const uint8_t *)info, sizeof(info) - 1);
  EVP_AEAD_CTX *aes = EVP_AEAD_CTX_new(EVP_aead_aes_128_gcm(), key, 16, 0);
  uint8_t nonce[12] = {};

  auto sealed = recvp(s, 1);
  std::vector<uint8_t> plain(sealed.size());
  if (!EVP_AEAD_CTX_open(aes, plain.data(), &n, plain.size(), nonce, 12, sealed.data(), sealed.size(), nullptr, 0)) {
    puts("codigo incorrecto"); close(c); return 2;
  }
  if (n != 8192 || plain[0] != 0) die("PeerInfo");
  printf("clave %s\n", (char *)&plain[1]);
  std::vector<uint8_t> mine(8192), out(8192 + 16); mine[0] = 1; strcpy((char *)&mine[1], "adb-PRUEBA-celio");
  EVP_AEAD_CTX_seal(aes, out.data(), &n, out.size(), nonce, 12, mine.data(), mine.size(), nullptr, 0);
  out.resize(n); sendp(s, 1, out);
  SSL_shutdown(s); close(c);
}
