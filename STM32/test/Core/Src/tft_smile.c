
#include "main.h"
#include "tft_smile.h"
#include "tft_pins.h"
#include "smile_image.h"
#include "angry_image.h"
#include "reminder_image.h"

#define TFT_WIDTH   160
#define TFT_HEIGHT  128

// 螢幕座標偏移量
#define TFT_X_OFFSET 0
#define TFT_Y_OFFSET 0

#define HI(p,n) ((p)->BSRR = (uint32_t)(n))
#define LO(p,n) ((p)->BSRR = (uint32_t)(n) << 16)

//======================================
// GPIO 初始化
//======================================
static void out(GPIO_TypeDef *p, uint16_t n)
{
    GPIO_InitTypeDef g = {0};

    g.Pin = n;
    g.Mode = GPIO_MODE_OUTPUT_PP;
    g.Pull = GPIO_NOPULL;
    g.Speed = GPIO_SPEED_FREQ_HIGH;

    HAL_GPIO_Init(p, &g);
}

//======================================
// Software SPI 傳送 8-bit
//======================================
static void send8(uint8_t v)
{
    for (uint8_t m = 0x80; m; m >>= 1)
    {
        LO(TFT_CLK_PORT, TFT_CLK_PIN);

        if (v & m)
        {
            HI(TFT_SDA_PORT, TFT_SDA_PIN);
        }
        else
        {
            LO(TFT_SDA_PORT, TFT_SDA_PIN);
        }

        HI(TFT_CLK_PORT, TFT_CLK_PIN);
    }

    LO(TFT_CLK_PORT, TFT_CLK_PIN);
}

//======================================
// 傳送 LCD 指令
//======================================
static void cmd(uint8_t c,
                const uint8_t *data,
                uint8_t n)
{
    LO(TFT_CS_PORT, TFT_CS_PIN);
    LO(TFT_DC_PORT, TFT_DC_PIN);

    send8(c);

    HI(TFT_DC_PORT, TFT_DC_PIN);

    for (uint8_t i = 0; i < n; i++)
    {
        send8(data[i]);
    }

    HI(TFT_CS_PORT, TFT_CS_PIN);
}

//======================================
// 設定顯示範圍
//======================================
static void window(uint16_t x0,
                   uint16_t y0,
                   uint16_t x1,
                   uint16_t y1)
{
    x0 += TFT_X_OFFSET;
    x1 += TFT_X_OFFSET;
    y0 += TFT_Y_OFFSET;
    y1 += TFT_Y_OFFSET;

    uint8_t x[] = {
        x0 >> 8, x0 & 0xFF,
        x1 >> 8, x1 & 0xFF
    };

    uint8_t y[] = {
        y0 >> 8, y0 & 0xFF,
        y1 >> 8, y1 & 0xFF
    };

    cmd(0x2A, x, 4);
    cmd(0x2B, y, 4);
    cmd(0x2C, 0, 0);
}

//======================================
// ST7735 初始化
//======================================
void TFT_Init(void)
{
    __HAL_RCC_GPIOA_CLK_ENABLE();
    __HAL_RCC_GPIOB_CLK_ENABLE();

    HI(TFT_CS_PORT, TFT_CS_PIN);
    HI(TFT_RST_PORT, TFT_RST_PIN);
    HI(TFT_DC_PORT, TFT_DC_PIN);

    LO(TFT_CLK_PORT, TFT_CLK_PIN);
    LO(TFT_SDA_PORT, TFT_SDA_PIN);

    out(TFT_CS_PORT, TFT_CS_PIN);
    out(TFT_RST_PORT, TFT_RST_PIN);
    out(TFT_DC_PORT, TFT_DC_PIN);
    out(TFT_SDA_PORT, TFT_SDA_PIN);
    out(TFT_CLK_PORT, TFT_CLK_PIN);

    // 硬體重置
    HI(TFT_RST_PORT, TFT_RST_PIN);
    HAL_Delay(10);

    LO(TFT_RST_PORT, TFT_RST_PIN);
    HAL_Delay(20);

    HI(TFT_RST_PORT, TFT_RST_PIN);
    HAL_Delay(120);

    // Software Reset
    cmd(0x01, 0, 0);
    HAL_Delay(150);

    // Sleep Out
    cmd(0x11, 0, 0);
    HAL_Delay(150);

    // Frame Rate Control
    cmd(0xB1,
        (uint8_t[]){0x01, 0x2C, 0x2D}, 3);

    cmd(0xB2,
        (uint8_t[]){0x01, 0x2C, 0x2D}, 3);

    cmd(0xB3,
        (uint8_t[]){
            0x01, 0x2C, 0x2D,
            0x01, 0x2C, 0x2D
        }, 6);

    // Display Inversion Control
    cmd(0xB4, (uint8_t[]){0x07}, 1);

    // Power Control
    cmd(0xC0,
        (uint8_t[]){0xA2, 0x02, 0x84}, 3);

    cmd(0xC1, (uint8_t[]){0xC5}, 1);

    cmd(0xC2,
        (uint8_t[]){0x0A, 0x00}, 2);

    cmd(0xC3,
        (uint8_t[]){0x8A, 0x2A}, 2);

    cmd(0xC4,
        (uint8_t[]){0x8A, 0xEE}, 2);

    cmd(0xC5, (uint8_t[]){0x0E}, 1);

    // Inversion Off
    cmd(0x20, 0, 0);

    // 橫向顯示 160 x 128，使用 RGB 色彩順序
    cmd(0x36, (uint8_t[]){0xA0}, 1);

    // RGB565，16-bit 色彩
    cmd(0x3A, (uint8_t[]){0x05}, 1);

    // Normal Display Mode
    cmd(0x13, 0, 0);
    HAL_Delay(10);

    // Display ON
    cmd(0x29, 0, 0);
    HAL_Delay(100);
}

//======================================
// 全螢幕填色
//======================================
void TFT_FillColor(uint16_t color)
{
    window(0, 0,
           TFT_WIDTH - 1,
           TFT_HEIGHT - 1);

    LO(TFT_CS_PORT, TFT_CS_PIN);
    HI(TFT_DC_PORT, TFT_DC_PIN);

    for (uint32_t i = 0;
         i < TFT_WIDTH * TFT_HEIGHT;
         i++)
    {
        send8(color >> 8);
        send8(color & 0xFF);
    }

    HI(TFT_CS_PORT, TFT_CS_PIN);
}

//======================================
// 顯示笑臉
//======================================
void TFT_ShowSmile(void)
{
    window(0, 0,
           TFT_WIDTH - 1,
           TFT_HEIGHT - 1);

    LO(TFT_CS_PORT, TFT_CS_PIN);
    HI(TFT_DC_PORT, TFT_DC_PIN);

    for (uint16_t y = 0; y < TFT_HEIGHT; y++)
    {
        for (uint16_t x = 0; x < TFT_WIDTH; x++)
        {
            // 背景顏色
            uint16_t c = 0x0865;

            // 將 120 x 120 圖片置中
            if (x >= 20 && x < 140 &&
                y >= 4  && y < 124)
            {
                uint16_t img_x = x - 20;
                uint16_t img_y = y - 4;

                c = smile_palette[
                    smile_pixels[img_y * 120 + img_x]
                ];
            }

            send8(c >> 8);
            send8(c & 0xFF);
        }
    }

    HI(TFT_CS_PORT, TFT_CS_PIN);
}
//======================================
// 顯示生氣
//======================================
void TFT_ShowAngry(void)
{
    window(0, 0,
           TFT_WIDTH - 1,
           TFT_HEIGHT - 1);

    LO(TFT_CS_PORT, TFT_CS_PIN);
    HI(TFT_DC_PORT, TFT_DC_PIN);

    for (uint16_t y = 0; y < TFT_HEIGHT; y++)
    {
        for (uint16_t x = 0; x < TFT_WIDTH; x++)
        {
            // 背景顏色
            uint16_t c = 0x0865;

            // 將 120 x 120 圖片置中
            if (x >= 20 && x < 140 &&
                y >= 4  && y < 124)
            {
                uint16_t img_x = x - 20;
                uint16_t img_y = y - 4;

                c = angry_palette[
                    angry_pixels[img_y * 120 + img_x]
                ];
            }

            send8(c >> 8);
            send8(c & 0xFF);
        }
    }

    HI(TFT_CS_PORT, TFT_CS_PIN);
}

//======================================
// 顯示提前五分鐘提醒表情
//======================================
void TFT_ShowReminder(void)
{
    window(0, 0,
           TFT_WIDTH - 1,
           TFT_HEIGHT - 1);

    LO(TFT_CS_PORT, TFT_CS_PIN);
    HI(TFT_DC_PORT, TFT_DC_PIN);

    for (uint16_t y = 0; y < TFT_HEIGHT; y++)
    {
        for (uint16_t x = 0; x < TFT_WIDTH; x++)
        {
            // 背景顏色
            uint16_t c = 0x0865;

            // 將 120 x 120 圖片置中
            if (x >= 20 && x < 140 &&
                y >= 4  && y < 124)
            {
                uint16_t img_x = x - 20;
                uint16_t img_y = y - 4;

                c = reminder_palette[
                    reminder_pixels[img_y * 120 + img_x]
                ];
            }

            send8(c >> 8);
            send8(c & 0xFF);
        }
    }

    HI(TFT_CS_PORT, TFT_CS_PIN);
}
