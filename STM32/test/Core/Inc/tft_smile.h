#ifndef TFT_SMILE_H
#define TFT_SMILE_H

#include <stdint.h>

void TFT_Init(void);
void TFT_ShowSmile(void);
void TFT_ShowAngry(void);
void TFT_ShowReminder(void);
void TFT_FillColor(uint16_t color);

#endif /* TFT_SMILE_H */
