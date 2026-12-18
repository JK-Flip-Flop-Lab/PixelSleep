
#ifndef TFT_PINS_H
#define TFT_PINS_H

#include "main.h"

// CS
#define TFT_CS_PORT     GPIOB
#define TFT_CS_PIN      GPIO_PIN_1

// RST
#define TFT_RST_PORT    GPIOB
#define TFT_RST_PIN     GPIO_PIN_0

// DC
#define TFT_DC_PORT     GPIOB
#define TFT_DC_PIN      GPIO_PIN_2

// SDA (MOSI)
#define TFT_SDA_PORT    GPIOB
#define TFT_SDA_PIN     GPIO_PIN_5

// CLK (SCK)
#define TFT_CLK_PORT    GPIOA
#define TFT_CLK_PIN     GPIO_PIN_5

#endif

