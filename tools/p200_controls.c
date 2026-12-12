/* Exhaustively probe UVC VideoControl controls on the P200 (read-only).
 * Build: gcc tools/p200_controls.c -Iinclude -Lbuild-linux -luvc -lusb-1.0 -lpthread -o p200_controls
 */
#include "libuvc/libuvc.h"
#include <stdio.h>
#include <string.h>

static const char *req_name(enum uvc_req_code r) {
  switch (r) {
  case UVC_GET_CUR: return "CUR";
  case UVC_GET_MIN: return "MIN";
  case UVC_GET_MAX: return "MAX";
  case UVC_GET_RES: return "RES";
  case UVC_GET_DEF: return "DEF";
  default: return "?";
  }
}

int main(void) {
  uvc_context_t *ctx;
  uvc_device_t *dev;
  uvc_device_handle_t *devh;
  uvc_error_t res;

  if ((res = uvc_init(&ctx, NULL)) < 0) { uvc_perror(res, "uvc_init"); return 1; }
  if ((res = uvc_find_device(ctx, &dev, 0x12d1, 0x4341, NULL)) < 0) {
    uvc_perror(res, "find"); return 1;
  }
  if ((res = uvc_open(dev, &devh)) < 0) { uvc_perror(res, "open"); return 1; }

  printf("unit sel INFO LEN  MIN        MAX        DEF        CUR\n");
  printf("---- --- ---- ---  ---------- ---------- ---------- ----------\n");
  for (uint8_t unit = 1; unit <= 20; unit++) {
    for (uint8_t sel = 0; sel <= 32; sel++) {
      uint8_t info[1] = {0};
      int r = uvc_get_ctrl(devh, unit, sel, info, 1, UVC_GET_INFO);
      if (r < 0) continue;                 /* control absent */

      int len = uvc_get_ctrl_len(devh, unit, sel);
      int width = (len > 0 && len <= 8) ? len : 2;
      printf("  %2u  %2u   %02x  %2d ", unit, sel, info[0], len);
      for (int i = 0; i < 4; i++) {
        enum uvc_req_code q = (i == 0) ? UVC_GET_MIN : (i == 1) ? UVC_GET_MAX
                            : (i == 2) ? UVC_GET_DEF : UVC_GET_CUR;
        uint8_t b[8] = {0};
        int n = uvc_get_ctrl(devh, unit, sel, b, width, q);
        if (n < 0) { printf("%-10s ", "ERR"); continue; }
        if (n == 1) printf("%-10u ", b[0]);
        else if (n == 2) printf("%-10d ", (int16_t) (b[0] | b[1] << 8));
        else {
          printf("[");
          for (int k = 0; k < n && k < 8; k++) printf("%02x", b[k]);
          printf("] ");
        }
      }
      printf("\n");
    }
  }

  printf("\nLegend: INFO bit0=SET_CUR supported, bit1=GET_CUR/LEN/INFO supported (UVC 1.1).\n");
  uvc_close(devh);
  uvc_unref_device(dev);
  uvc_exit(ctx);
  return 0;
}
