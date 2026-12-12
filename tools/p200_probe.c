/* P200 control/stream probe using libuvc.
 * Build: gcc tools/p200_probe.c -Iinclude -Lbuild-linux -luvc -lusb-1.0 -lpthread -o p200_probe
 * Run:   LD_LIBRARY_PATH=build-linux ./p200_probe [--stream] [--seconds N]
 */
#include "libuvc/libuvc.h"
#include <inttypes.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

static void hexdump(const char *label, uint8_t *data, int len) {
  printf("    %-10s", label);
  for (int i = 0; i < len; i++) printf(" %02x", data[i]);
  if (len == 1) printf("   (u8=%u, i8=%d)", data[0], (int8_t) data[0]);
  if (len == 2) {
    uint16_t u = data[0] | (data[1] << 8);
    printf("   (u16=%u, i16=%d)", u, (int16_t) u);
  }
  printf("\n");
}

static void probe_ctrl(uvc_device_handle_t *devh, uint8_t unit, uint8_t selector,
                       const char *name) {
  uint8_t buf[16];
  int len;

  printf("  %s (unit %u selector %u):\n", name, unit, selector);

  len = uvc_get_ctrl_len(devh, unit, selector);
  printf("    GET_LEN -> ret=%d", len);
  if (len > 0) printf(" len=%u", (unsigned) len);
  printf("\n");

  int width = (len > 0 && buf[0] > 0 && buf[0] <= 8) ? buf[0] : 2;

  struct { enum uvc_req_code req; const char *label; } reqs[] = {
    {UVC_GET_INFO, "INFO"}, {UVC_GET_MIN, "MIN"}, {UVC_GET_MAX, "MAX"},
    {UVC_GET_RES, "RES"}, {UVC_GET_DEF, "DEF"}, {UVC_GET_CUR, "CUR"}
  };
  for (unsigned i = 0; i < sizeof(reqs) / sizeof(reqs[0]); i++) {
    memset(buf, 0, sizeof(buf));
    int r = uvc_get_ctrl(devh, unit, selector, buf, width, reqs[i].req);
    printf("    %-5s -> ret=%d", reqs[i].label, r);
    if (r > 0) {
      printf("\n");
      hexdump("", buf, r);
    } else {
      printf(" (%s)\n", uvc_strerror((uvc_error_t) r));
    }
  }
}

static int stream_test(uvc_device_handle_t *devh, int seconds) {
  uvc_stream_ctrl_t ctrl;
  uvc_error_t res = uvc_get_stream_ctrl_format_size(
      devh, &ctrl, UVC_FRAME_FORMAT_MJPEG, 1280, 720, 30);
  if (res < 0) {
    uvc_perror(res, "get_stream_ctrl 1280x720");
    return 1;
  }
  printf("  streaming MJPEG 1280x720 for %d s ...\n", seconds);
  res = uvc_start_streaming(devh, &ctrl, NULL, NULL, 0);
  if (res < 0) {
    uvc_perror(res, "start_streaming");
    return 1;
  }
  sleep(seconds);
  uvc_stop_streaming(devh);
  printf("  stream stopped\n");
  return 0;
}

int main(int argc, char **argv) {
  uvc_context_t *ctx = NULL;
  uvc_device_t *dev = NULL;
  uvc_device_handle_t *devh = NULL;
  uvc_error_t res;
  int do_stream = 0, seconds = 5;

  for (int i = 1; i < argc; i++) {
    if (!strcmp(argv[i], "--stream")) do_stream = 1;
    else if (!strcmp(argv[i], "--seconds") && i + 1 < argc) seconds = atoi(argv[++i]);
    else printf("unknown arg: %s\n", argv[i]);
  }

  res = uvc_init(&ctx, NULL);
  if (res < 0) { uvc_perror(res, "uvc_init"); return 1; }

  res = uvc_find_device(ctx, &dev, 0x12d1, 0x4341, NULL);
  if (res < 0) {
    uvc_perror(res, "uvc_find_device (12d1:4341)");
    uvc_exit(ctx);
    return 1;
  }

  res = uvc_open(dev, &devh);
  if (res < 0) {
    uvc_perror(res, "uvc_open");
    uvc_exit(ctx);
    return 1;
  }

  printf("=== device descriptor ===\n");
  uvc_print_diag(devh, stdout);

  printf("=== Processing Unit controls ===\n");
  probe_ctrl(devh, 2, 2, "brightness");

  printf("=== brightness write/readback test ===\n");
  int len = uvc_get_ctrl_len(devh, 2, 2);
  int width = (len == 1 || len == 2) ? len : 2;
  printf("  using %d-byte writes\n", width);
  const int values[] = {-64, -32, 0, 32, 64, 100};
  for (unsigned i = 0; i < sizeof(values) / sizeof(values[0]); i++) {
    uint8_t data[2] = {0, 0};
    if (width == 1) data[0] = (uint8_t) (int8_t) values[i];
    else { data[0] = (uint8_t) (int16_t) values[i]; data[1] = ((uint16_t) (int16_t) values[i]) >> 8; }
    int w = uvc_set_ctrl(devh, 2, 2, data, width);
    uint8_t back[2] = {0, 0};
    int r = uvc_get_ctrl(devh, 2, 2, back, width, UVC_GET_CUR);
    printf("  set %4d -> write=%d read=%d cur=", values[i], w, r);
    if (r > 0) hexdump("", back, r); else printf("(error)\n");
  }

  printf("=== Extension Unit probes (unit 10, read-only) ===\n");
  for (uint8_t sel = 1; sel <= 16; sel++) {
    uint8_t info[8] = {0};
    int r = uvc_get_ctrl(devh, 10, sel, info, 1, UVC_GET_INFO);
    if (r < 0) continue;
    printf("  XU selector %u: INFO=%02x", sel, info[0]);
    int l = uvc_get_ctrl_len(devh, 10, sel);
    printf(" LEN=%d", l);
    if (l > 0 && l <= 16) {
      uint8_t buf[16] = {0};
      int rc = uvc_get_ctrl(devh, 10, sel, buf, l, UVC_GET_CUR);
      if (rc > 0) { printf(" CUR:"); for (int i = 0; i < rc; i++) printf(" %02x", buf[i]); }
      else printf(" CUR_ERR=%d", rc);
    }
    printf("\n");
  }

  if (do_stream) stream_test(devh, seconds);

  uvc_close(devh);
  uvc_unref_device(dev);
  uvc_exit(ctx);
  return 0;
}
