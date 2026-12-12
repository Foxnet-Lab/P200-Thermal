/* Readback test for P200 UVC controls. Restores original values after each test.
 * Build: gcc tools/p200_writetest.c -Iinclude -Ibuild-linux/include -Lbuild-linux -luvc -lusb-1.0 -lpthread -o p200_writetest
 */
#include "libuvc/libuvc.h"
#include <stdio.h>
#include <string.h>

static void dump(const char *tag, uint8_t *b, int n) {
  printf("%s:", tag);
  for (int i = 0; i < n; i++) printf(" %02x", b[i]);
  printf("\n");
}

static int read_cur(uvc_device_handle_t *h, uint8_t u, uint8_t s,
                    uint8_t *out, int width) {
  memset(out, 0, 8);
  return uvc_get_ctrl(h, u, s, out, width, UVC_GET_CUR);
}

static void test_u16(uvc_device_handle_t *h, uint8_t u, uint8_t s,
                     const int *values, int nvalues) {
  uint8_t orig[8], b[8], w[2];
  int rn = read_cur(h, u, s, orig, 2);
  printf("\n=== unit %u sel %u (orig ", u, s);
  dump("", orig, rn > 0 ? rn : 0);
  for (int i = 0; i < nvalues; i++) {
    uint16_t v = (uint16_t) values[i];
    w[0] = v & 0xff; w[1] = v >> 8;
    int wr = uvc_set_ctrl(h, u, s, w, 2);
    rn = read_cur(h, u, s, b, 2);
    printf("  set %5d -> write=%d cur=", values[i], wr);
    dump("", b, rn > 0 ? rn : 0);
  }
  uvc_set_ctrl(h, u, s, orig, 2);
  rn = read_cur(h, u, s, b, 2);
  printf("  restored -> "); dump("", b, rn > 0 ? rn : 0);
}

static void test_u8(uvc_device_handle_t *h, uint8_t u, uint8_t s,
                    const int *values, int nvalues) {
  uint8_t orig[8], b[8], w[1];
  int rn = read_cur(h, u, s, orig, 1);
  printf("\n=== unit %u sel %u (orig ", u, s);
  dump("", orig, rn > 0 ? rn : 0);
  for (int i = 0; i < nvalues; i++) {
    w[0] = (uint8_t) values[i];
    int wr = uvc_set_ctrl(h, u, s, w, 1);
    rn = read_cur(h, u, s, b, 1);
    printf("  set %5d -> write=%d cur=", values[i], wr);
    dump("", b, rn > 0 ? rn : 0);
  }
  uvc_set_ctrl(h, u, s, orig, 1);
  rn = read_cur(h, u, s, b, 1);
  printf("  restored -> "); dump("", b, rn > 0 ? rn : 0);
}

int main(void) {
  uvc_context_t *ctx;
  uvc_device_t *dev;
  uvc_device_handle_t *h;
  uvc_error_t res;

  if ((res = uvc_init(&ctx, NULL)) < 0) { uvc_perror(res, "init"); return 1; }
  if ((res = uvc_find_device(ctx, &dev, 0x12d1, 0x4341, NULL)) < 0) {
    uvc_perror(res, "find"); return 1;
  }
  if ((res = uvc_open(dev, &h)) < 0) { uvc_perror(res, "open"); return 1; }

  const int ct4[] = {10, 100, 500, 1000, 2000};
  test_u16(h, 1, 4, ct4, 5);

  const int ct2[] = {0, 1, 2, 4, 8};
  test_u8(h, 1, 2, ct2, 5);

  const int pu2[] = {0, 25, 75, 100};
  test_u16(h, 2, 2, pu2, 4);

  /* XU: LEN says 4 but GET_CUR returns 1 byte; try both write widths. */
  for (uint8_t sel = 0; sel <= 8; sel++) {
    uint8_t orig[8], b[8], w4[4] = {0}, w1[1] = {0};
    int rn = read_cur(h, 10, sel, orig, 4);
    printf("\n=== XU unit 10 sel %u (orig ", sel);
    dump("", orig, rn > 0 ? rn : 0);
    for (int v = 0; v <= 6; v += 6) {
      w4[0] = (uint8_t) v;
      int wr = uvc_set_ctrl(h, 10, sel, w4, 4);
      rn = read_cur(h, 10, sel, b, 4);
      printf("  4-byte set %d -> write=%d cur=", v, wr);
      dump("", b, rn > 0 ? rn : 0);
    }
    for (int v = 0; v <= 6; v += 6) {
      w1[0] = (uint8_t) v;
      int wr = uvc_set_ctrl(h, 10, sel, w1, 1);
      rn = read_cur(h, 10, sel, b, 4);
      printf("  1-byte set %d -> write=%d cur=", v, wr);
      dump("", b, rn > 0 ? rn : 0);
    }
    uvc_set_ctrl(h, 10, sel, orig, 4);
    rn = read_cur(h, 10, sel, b, 4);
    printf("  restored -> "); dump("", b, rn > 0 ? rn : 0);
  }

  uvc_close(h);
  uvc_unref_device(dev);
  uvc_exit(ctx);
  return 0;
}
