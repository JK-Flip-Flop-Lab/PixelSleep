/* USER CODE BEGIN Header */
/**
  ******************************************************************************
  * @file           : main.c
  * @brief          : Main program body
  ******************************************************************************
  */
/* USER CODE END Header */
/* Includes ------------------------------------------------------------------*/
#include "main.h"
/* Private includes ----------------------------------------------------------*/
/* USER CODE BEGIN Includes */
#include "string.h"
#include "tft_smile.h"
/* USER CODE END Includes */

/* Private typedef -----------------------------------------------------------*/
/* USER CODE BEGIN PTD */

/* USER CODE END PTD */

/* Private define ------------------------------------------------------------*/
/* USER CODE BEGIN PD */
#define SEG7_OFF 10
/* USER CODE END PD */

/* Private macro -------------------------------------------------------------*/
/* USER CODE BEGIN PM */

/* USER CODE END PM */

/* Private variables ---------------------------------------------------------*/
ADC_HandleTypeDef hadc;

TIM_HandleTypeDef htim6;

UART_HandleTypeDef huart1;
DMA_HandleTypeDef hdma_usart1_rx;

/* USER CODE BEGIN PV */

// UART DMA 接收緩衝區
uint8_t uart_temp[32] = {0};

// 七段顯示器編碼 (dp, g ~ a)
const uint8_t seg7_table[] = {
    0x3F,  // 0
    0x06,  // 1
    0x5B,  // 2
    0x4F,  // 3
    0x66,  // 4
    0x6D,  // 5
    0x7D,  // 6
    0x07,  // 7
    0x7F,  // 8
    0x6F,  // 9
    0x00   // OFF
};

// 七段顯示器四位數字
uint8_t seg7_data[4] = {
    SEG7_OFF,
    SEG7_OFF,
    SEG7_OFF,
    SEG7_OFF
};

// 儲存目前時間
volatile uint8_t hour = 0;
volatile uint8_t minute = 0;

// 四位數字整合成一筆資料
// 0xAAAA 代表四位全部熄滅
volatile uint16_t display_time = 0xAAAA;
// 儲存 ESP32 傳來的正常時鐘時間
volatile uint16_t clock_time = 0xAAAA;

// 表情狀態：0 = 笑臉，1 = 生氣，2 = 提醒
volatile uint8_t expression_flag = 0;

// 記錄上一次顯示的表情
uint8_t last_expression = 255;

// 暫存 UART 傳入的新指令
volatile uint8_t pending_expression = 255;

// 倒數計時控制
uint8_t countdown_active = 0;

// 記錄倒數開始時間
uint32_t countdown_start = 0;

// 倒數計時五分鐘，單位為 ms
#define TEST_MODE 0
#if TEST_MODE
#define COUNTDOWN_MS 10000UL
#else
#define COUNTDOWN_MS 300000UL
#endif
/* USER CODE END PV */

/* Private function prototypes -----------------------------------------------*/
void SystemClock_Config(void);
static void MX_GPIO_Init(void);
static void MX_DMA_Init(void);
static void MX_USART1_UART_Init(void);
static void MX_TIM6_Init(void);
static void MX_ADC_Init(void);
/* USER CODE BEGIN PFP */

void Display_Output(void);
void Time_Update(uint8_t h, uint8_t m);
void UART_Process(uint8_t *data, uint16_t length);
void UART_Start_Receive(void);

/* USER CODE END PFP */

/* Private user code ---------------------------------------------------------*/
/* USER CODE BEGIN 0 */

/* USER CODE END 0 */

/**
  * @brief  The application entry point.
  * @retval int
  */
int main(void)
{

  /* USER CODE BEGIN 1 */

  /* USER CODE END 1 */

  /* MCU Configuration--------------------------------------------------------*/

  /* Reset of all peripherals, Initializes the Flash interface and the Systick. */
  HAL_Init();

  /* USER CODE BEGIN Init */

  /* USER CODE END Init */

  /* Configure the system clock */
  SystemClock_Config();

  /* USER CODE BEGIN SysInit */

  /* USER CODE END SysInit */

  /* Initialize all configured peripherals */
  MX_GPIO_Init();
  MX_DMA_Init();
  MX_USART1_UART_Init();
  MX_TIM6_Init();
  MX_ADC_Init();
  /* USER CODE BEGIN 2 */

  // 啟動 UART DMA 接收
  UART_Start_Receive();

  // 啟動 TIM6 中斷
  // 用於七段顯示器動態掃描
  if (HAL_TIM_Base_Start_IT(&htim6) != HAL_OK)
  {
	Error_Handler();
  }

  // 初始化 TFT LCD
  TFT_Init();

  // last_expression 初始值為 255，主迴圈首次執行時繪製笑臉。

  /* USER CODE END 2 */

  /* Infinite loop */
  /* USER CODE BEGIN WHILE */

  while (1)
  {
	//======================================
	// 1. 取得 UART 傳入的新指令
	//======================================
	uint32_t primask = __get_PRIMASK();

	__disable_irq();

	uint8_t command = pending_expression;
	pending_expression = 255;

	__set_PRIMASK(primask);

	uint32_t now = HAL_GetTick();

	//======================================
	// 2. 判斷是否切換狀態
	//======================================
	if (command != 255)
	{
		if (command == 0)
		{
			// 恢復待機
			expression_flag = 0;
			countdown_active = 0;
		}
		else if (command == 1 || command == 2)
		{
			// 進入新的倒數狀態
			expression_flag = command;

			// 重新開始五分鐘倒數
			countdown_active = 1;
			countdown_start = now;
		}
	}

	//======================================
	// 3. 五分鐘倒數功能
	//======================================
	if (countdown_active == 1)
	{
		uint32_t elapsed =
			now - countdown_start;

		if (elapsed >= COUNTDOWN_MS)
		{
			if (expression_flag == 1 &&
				elapsed < COUNTDOWN_MS + 5000UL)
			{
				// 生氣倒數結束，等待 ESP32 回傳下一輪指令。
				// 收到 0 或 1 會立即處理，最多等待五秒作為通訊保護。
				display_time = 0x0000;
			}
			else
			{
				// 提醒倒數結束立即恢復，或生氣倒數通訊逾時恢復。
				countdown_active = 0;
				expression_flag = 0;
				display_time = clock_time;
			}
		}
		else
		{
			// 計算剩餘秒數
			uint32_t remaining =
				(COUNTDOWN_MS - elapsed + 999)
				/ 1000;

			uint8_t min = remaining / 60;
			uint8_t sec = remaining % 60;

			// 七段顯示器 MM:SS
			display_time =
				((uint16_t)(min / 10) << 12) |
				((uint16_t)(min % 10) << 8)  |
				((uint16_t)(sec / 10) << 4)  |
				((uint16_t)(sec % 10));
		}
	}
	else
	{
		// 正常時鐘模式
		display_time = clock_time;
	}

	//======================================
	// 4. TFT 表情控制
	//======================================
	uint8_t current_expression =
		expression_flag;

	if (current_expression != last_expression)
	{
		switch (current_expression)
		{
			case 0:
				TFT_ShowSmile();
				break;

			case 1:
				TFT_ShowAngry();
				break;

			case 2:
				TFT_ShowReminder();
				break;

			default:
				break;
		}

		last_expression = current_expression;
	}
	/* USER CODE END WHILE */

	/* USER CODE BEGIN 3 */
  }

  /* USER CODE END 3 */
}

/**
  * @brief System Clock Configuration
  * @retval None
  */
void SystemClock_Config(void)
{
  RCC_OscInitTypeDef RCC_OscInitStruct = {0};
  RCC_ClkInitTypeDef RCC_ClkInitStruct = {0};
  RCC_PeriphCLKInitTypeDef PeriphClkInit = {0};

  /** Configure the main internal regulator output voltage
  */
  __HAL_PWR_VOLTAGESCALING_CONFIG(PWR_REGULATOR_VOLTAGE_SCALE1);

  /** Initializes the RCC Oscillators according to the specified parameters
  * in the RCC_OscInitTypeDef structure.
  */
  RCC_OscInitStruct.OscillatorType = RCC_OSCILLATORTYPE_HSI;
  RCC_OscInitStruct.HSIState = RCC_HSI_ON;
  RCC_OscInitStruct.HSICalibrationValue = RCC_HSICALIBRATION_DEFAULT;
  RCC_OscInitStruct.PLL.PLLState = RCC_PLL_ON;
  RCC_OscInitStruct.PLL.PLLSource = RCC_PLLSOURCE_HSI;
  RCC_OscInitStruct.PLL.PLLMUL = RCC_PLLMUL_4;
  RCC_OscInitStruct.PLL.PLLDIV = RCC_PLLDIV_2;
  if (HAL_RCC_OscConfig(&RCC_OscInitStruct) != HAL_OK)
  {
    Error_Handler();
  }

  /** Initializes the CPU, AHB and APB buses clocks
  */
  RCC_ClkInitStruct.ClockType = RCC_CLOCKTYPE_HCLK|RCC_CLOCKTYPE_SYSCLK
                              |RCC_CLOCKTYPE_PCLK1|RCC_CLOCKTYPE_PCLK2;
  RCC_ClkInitStruct.SYSCLKSource = RCC_SYSCLKSOURCE_PLLCLK;
  RCC_ClkInitStruct.AHBCLKDivider = RCC_SYSCLK_DIV1;
  RCC_ClkInitStruct.APB1CLKDivider = RCC_HCLK_DIV1;
  RCC_ClkInitStruct.APB2CLKDivider = RCC_HCLK_DIV1;

  if (HAL_RCC_ClockConfig(&RCC_ClkInitStruct, FLASH_LATENCY_1) != HAL_OK)
  {
    Error_Handler();
  }
  PeriphClkInit.PeriphClockSelection = RCC_PERIPHCLK_USART1;
  PeriphClkInit.Usart1ClockSelection = RCC_USART1CLKSOURCE_PCLK2;
  if (HAL_RCCEx_PeriphCLKConfig(&PeriphClkInit) != HAL_OK)
  {
    Error_Handler();
  }
}

/**
  * @brief ADC Initialization Function
  * @param None
  * @retval None
  */
static void MX_ADC_Init(void)
{

  /* USER CODE BEGIN ADC_Init 0 */

  /* USER CODE END ADC_Init 0 */

  ADC_ChannelConfTypeDef sConfig = {0};

  /* USER CODE BEGIN ADC_Init 1 */

  /* USER CODE END ADC_Init 1 */

  /** Configure the global features of the ADC (Clock, Resolution, Data Alignment and number of conversion)
  */
  hadc.Instance = ADC1;
  hadc.Init.OversamplingMode = DISABLE;
  hadc.Init.ClockPrescaler = ADC_CLOCK_SYNC_PCLK_DIV2;
  hadc.Init.Resolution = ADC_RESOLUTION_12B;
  hadc.Init.SamplingTime = ADC_SAMPLETIME_1CYCLE_5;
  hadc.Init.ScanConvMode = ADC_SCAN_DIRECTION_FORWARD;
  hadc.Init.DataAlign = ADC_DATAALIGN_RIGHT;
  hadc.Init.ContinuousConvMode = DISABLE;
  hadc.Init.DiscontinuousConvMode = DISABLE;
  hadc.Init.ExternalTrigConvEdge = ADC_EXTERNALTRIGCONVEDGE_NONE;
  hadc.Init.ExternalTrigConv = ADC_SOFTWARE_START;
  hadc.Init.DMAContinuousRequests = DISABLE;
  hadc.Init.EOCSelection = ADC_EOC_SINGLE_CONV;
  hadc.Init.Overrun = ADC_OVR_DATA_PRESERVED;
  hadc.Init.LowPowerAutoWait = DISABLE;
  hadc.Init.LowPowerFrequencyMode = DISABLE;
  hadc.Init.LowPowerAutoPowerOff = DISABLE;
  if (HAL_ADC_Init(&hadc) != HAL_OK)
  {
    Error_Handler();
  }

  /** Configure for the selected ADC regular channel to be converted.
  */
  sConfig.Channel = ADC_CHANNEL_0;
  sConfig.Rank = ADC_RANK_CHANNEL_NUMBER;
  if (HAL_ADC_ConfigChannel(&hadc, &sConfig) != HAL_OK)
  {
    Error_Handler();
  }
  /* USER CODE BEGIN ADC_Init 2 */

  /* USER CODE END ADC_Init 2 */

}

/**
  * @brief TIM6 Initialization Function
  * @param None
  * @retval None
  */
static void MX_TIM6_Init(void)
{

  /* USER CODE BEGIN TIM6_Init 0 */

  /* USER CODE END TIM6_Init 0 */

  TIM_MasterConfigTypeDef sMasterConfig = {0};

  /* USER CODE BEGIN TIM6_Init 1 */

  /* USER CODE END TIM6_Init 1 */
  htim6.Instance = TIM6;
  htim6.Init.Prescaler = 32-1;
  htim6.Init.CounterMode = TIM_COUNTERMODE_UP;
  htim6.Init.Period = 1000-1;
  htim6.Init.AutoReloadPreload = TIM_AUTORELOAD_PRELOAD_DISABLE;
  if (HAL_TIM_Base_Init(&htim6) != HAL_OK)
  {
    Error_Handler();
  }
  sMasterConfig.MasterOutputTrigger = TIM_TRGO_RESET;
  sMasterConfig.MasterSlaveMode = TIM_MASTERSLAVEMODE_DISABLE;
  if (HAL_TIMEx_MasterConfigSynchronization(&htim6, &sMasterConfig) != HAL_OK)
  {
    Error_Handler();
  }
  /* USER CODE BEGIN TIM6_Init 2 */

  /* USER CODE END TIM6_Init 2 */

}

/**
  * @brief USART1 Initialization Function
  * @param None
  * @retval None
  */
static void MX_USART1_UART_Init(void)
{

  /* USER CODE BEGIN USART1_Init 0 */

  /* USER CODE END USART1_Init 0 */

  /* USER CODE BEGIN USART1_Init 1 */

  /* USER CODE END USART1_Init 1 */
  huart1.Instance = USART1;
  huart1.Init.BaudRate = 115200;
  huart1.Init.WordLength = UART_WORDLENGTH_8B;
  huart1.Init.StopBits = UART_STOPBITS_1;
  huart1.Init.Parity = UART_PARITY_NONE;
  huart1.Init.Mode = UART_MODE_TX_RX;
  huart1.Init.HwFlowCtl = UART_HWCONTROL_NONE;
  huart1.Init.OverSampling = UART_OVERSAMPLING_16;
  huart1.Init.OneBitSampling = UART_ONE_BIT_SAMPLE_DISABLE;
  huart1.AdvancedInit.AdvFeatureInit = UART_ADVFEATURE_NO_INIT;
  if (HAL_UART_Init(&huart1) != HAL_OK)
  {
    Error_Handler();
  }
  /* USER CODE BEGIN USART1_Init 2 */

  /* USER CODE END USART1_Init 2 */

}

/**
  * Enable DMA controller clock
  */
static void MX_DMA_Init(void)
{

  /* DMA controller clock enable */
  __HAL_RCC_DMA1_CLK_ENABLE();

  /* DMA interrupt init */
  /* DMA1_Channel2_3_IRQn interrupt configuration */
  HAL_NVIC_SetPriority(DMA1_Channel2_3_IRQn, 0, 0);
  HAL_NVIC_EnableIRQ(DMA1_Channel2_3_IRQn);

}

/**
  * @brief GPIO Initialization Function
  * @param None
  * @retval None
  */
static void MX_GPIO_Init(void)
{
  GPIO_InitTypeDef GPIO_InitStruct = {0};
  /* USER CODE BEGIN MX_GPIO_Init_1 */

  /* USER CODE END MX_GPIO_Init_1 */

  /* GPIO Ports Clock Enable */
  __HAL_RCC_GPIOC_CLK_ENABLE();
  __HAL_RCC_GPIOA_CLK_ENABLE();
  __HAL_RCC_GPIOB_CLK_ENABLE();

  /*Configure GPIO pin Output Level */
  HAL_GPIO_WritePin(GPIOC, GPIO_PIN_13|GPIO_PIN_0|GPIO_PIN_1|GPIO_PIN_2
                          |GPIO_PIN_3|GPIO_PIN_4|GPIO_PIN_5|GPIO_PIN_6
                          |GPIO_PIN_7|GPIO_PIN_8|GPIO_PIN_9|GPIO_PIN_10
                          |GPIO_PIN_11|GPIO_PIN_12, GPIO_PIN_RESET);

  /*Configure GPIO pin Output Level */
  HAL_GPIO_WritePin(GPIOA, GPIO_PIN_1|GPIO_PIN_4|GPIO_PIN_5|GPIO_PIN_6
                          |GPIO_PIN_7|GPIO_PIN_8|GPIO_PIN_15, GPIO_PIN_RESET);

  /*Configure GPIO pins : PC13 PC0 PC1 PC2
                           PC3 PC4 PC5 PC6
                           PC7 PC8 PC9 PC10
                           PC11 PC12 */
  GPIO_InitStruct.Pin = GPIO_PIN_13|GPIO_PIN_0|GPIO_PIN_1|GPIO_PIN_2
                          |GPIO_PIN_3|GPIO_PIN_4|GPIO_PIN_5|GPIO_PIN_6
                          |GPIO_PIN_7|GPIO_PIN_8|GPIO_PIN_9|GPIO_PIN_10
                          |GPIO_PIN_11|GPIO_PIN_12;
  GPIO_InitStruct.Mode = GPIO_MODE_OUTPUT_PP;
  GPIO_InitStruct.Pull = GPIO_NOPULL;
  GPIO_InitStruct.Speed = GPIO_SPEED_FREQ_LOW;
  HAL_GPIO_Init(GPIOC, &GPIO_InitStruct);

  /*Configure GPIO pins : PA1 PA4 PA5 PA6
                           PA7 PA8 PA15 */
  GPIO_InitStruct.Pin = GPIO_PIN_1|GPIO_PIN_4|GPIO_PIN_5|GPIO_PIN_6
                          |GPIO_PIN_7|GPIO_PIN_8|GPIO_PIN_15;
  GPIO_InitStruct.Mode = GPIO_MODE_OUTPUT_PP;
  GPIO_InitStruct.Pull = GPIO_NOPULL;
  GPIO_InitStruct.Speed = GPIO_SPEED_FREQ_LOW;
  HAL_GPIO_Init(GPIOA, &GPIO_InitStruct);

  /*Configure GPIO pins : PB3 PB4 PB6 */
  GPIO_InitStruct.Pin = GPIO_PIN_3|GPIO_PIN_4|GPIO_PIN_6;
  GPIO_InitStruct.Mode = GPIO_MODE_INPUT;
  GPIO_InitStruct.Pull = GPIO_NOPULL;
  HAL_GPIO_Init(GPIOB, &GPIO_InitStruct);

  /* USER CODE BEGIN MX_GPIO_Init_2 */

  /* USER CODE END MX_GPIO_Init_2 */
}

/* USER CODE BEGIN 4 */

//==================================================
// 啟動 UART DMA 接收
//==================================================
void UART_Start_Receive(void)
{
	//監聽UART1，如果接收到資料，DMA就把它放進uart_temp裡
    if (HAL_UARTEx_ReceiveToIdle_DMA(
            &huart1,
            uart_temp,
            sizeof(uart_temp)) != HAL_OK)
    {
        Error_Handler();
    }

    // 關閉 DMA Half Transfer 中斷
    __HAL_DMA_DISABLE_IT(huart1.hdmarx, DMA_IT_HT);
}


//==================================================
// 更新七段顯示器時間
//==================================================
void Time_Update(uint8_t h, uint8_t m)
{
    // 檢查時間是否正確
    if (h >= 24 || m >= 60)
    {
        return;
    }

    hour = h;
    minute = m;

    // 將四位數字組合成一筆 16-bit 資料
    // 避免掃描過程中讀到尚未更新完成的時間
    clock_time =
        ((uint16_t)(hour / 10) << 12) |
        ((uint16_t)(hour % 10) << 8)  |
        ((uint16_t)(minute / 10) << 4) |
        ((uint16_t)(minute % 10));
}


//==================================================
// UART 指令解析
// 接收格式：TIME HH:MM
// 例如：TIME 16:35
//==================================================

void UART_Process(uint8_t *data, uint16_t length)
{
    // 移除結尾的 CR 與 LF
    while (length > 0 &&
          (data[length - 1] == '\r' ||
           data[length - 1] == '\n'))
    {
        length--;
    }
    //======================================
    // 表情控制訊號
    //======================================
    if (length == 1)
    {
        switch (data[0])
        {
            case '0':
                pending_expression = 0;
                break;

            case '1':
                pending_expression = 1;
                break;

            case '2':
                pending_expression = 2;
                break;

            default:
                break;
        }
        return;
    }

    //======================================
    // 時間指令解析
    //======================================
    if (length != 10)
    {
        return;
    }

    if (memcmp(data, "TIME ", 5) != 0)
    {
        return;
    }

    if (data[7] != ':')
    {
        return;
    }

    // 確認時間為有效數字
    if (data[5] < '0' || data[5] > '9' ||
        data[6] < '0' || data[6] > '9' ||
        data[8] < '0' || data[8] > '9' ||
        data[9] < '0' || data[9] > '9')
    {
        return;
    }

    uint8_t h =
        (data[5] - '0') * 10 +
        (data[6] - '0');

    uint8_t m =
        (data[8] - '0') * 10 +
        (data[9] - '0');

    Time_Update(h, m);
}



//==================================================
// 七段顯示器動態掃描
//==================================================
void Display_Output(void)
{
    static uint8_t scan_cnt = 0;

    // 每次完整掃描開始時更新顯示資料
    if (scan_cnt == 0)
    {
        uint16_t value = display_time;

        seg7_data[0] = (value >> 12) & 0x0F;
        seg7_data[1] = (value >> 8)  & 0x0F;
        seg7_data[2] = (value >> 4)  & 0x0F;
        seg7_data[3] = value & 0x0F;
    }

    // Turn Off All Display Output
    HAL_GPIO_WritePin(GPIOC, GPIO_PIN_4, GPIO_PIN_RESET);
    HAL_GPIO_WritePin(GPIOC, GPIO_PIN_5, GPIO_PIN_RESET);
    HAL_GPIO_WritePin(GPIOC, GPIO_PIN_6, GPIO_PIN_RESET);
    HAL_GPIO_WritePin(GPIOC, GPIO_PIN_7, GPIO_PIN_RESET);
    HAL_GPIO_WritePin(GPIOC, GPIO_PIN_8, GPIO_PIN_RESET);
    HAL_GPIO_WritePin(GPIOC, GPIO_PIN_9, GPIO_PIN_RESET);
    HAL_GPIO_WritePin(GPIOC, GPIO_PIN_10, GPIO_PIN_RESET);
    HAL_GPIO_WritePin(GPIOC, GPIO_PIN_11, GPIO_PIN_RESET);

    // Change 74HC138 Decoder Output Scan Line
    HAL_GPIO_WritePin(
        GPIOC,
        GPIO_PIN_0,
        ((scan_cnt + 8) & 0x01) ?
        GPIO_PIN_SET : GPIO_PIN_RESET
    );

    HAL_GPIO_WritePin(
        GPIOC,
        GPIO_PIN_1,
        ((scan_cnt + 8) & 0x02) ?
        GPIO_PIN_SET : GPIO_PIN_RESET
    );

    HAL_GPIO_WritePin(
        GPIOC,
        GPIO_PIN_2,
        ((scan_cnt + 8) & 0x04) ?
        GPIO_PIN_SET : GPIO_PIN_RESET
    );

    HAL_GPIO_WritePin(
        GPIOC,
        GPIO_PIN_3,
        ((scan_cnt + 8) & 0x08) ?
        GPIO_PIN_SET : GPIO_PIN_RESET
    );

    // 取得七段顯示編碼
    uint8_t seg = seg7_table[seg7_data[scan_cnt]];

    // 第二位數字的小數點亮起
    // 例如 16.35
    if (scan_cnt == 1 &&
        seg7_data[scan_cnt] != SEG7_OFF)
    {
        seg |= 0x80;
    }

    // Segment a
    HAL_GPIO_WritePin(
        GPIOC, GPIO_PIN_4,
        (seg & 0x01) ?
        GPIO_PIN_SET : GPIO_PIN_RESET
    );

    // Segment b
    HAL_GPIO_WritePin(
        GPIOC, GPIO_PIN_5,
        (seg & 0x02) ?
        GPIO_PIN_SET : GPIO_PIN_RESET
    );

    // Segment c
    HAL_GPIO_WritePin(
        GPIOC, GPIO_PIN_6,
        (seg & 0x04) ?
        GPIO_PIN_SET : GPIO_PIN_RESET
    );

    // Segment d
    HAL_GPIO_WritePin(
        GPIOC, GPIO_PIN_7,
        (seg & 0x08) ?
        GPIO_PIN_SET : GPIO_PIN_RESET
    );

    // Segment e
    HAL_GPIO_WritePin(
        GPIOC, GPIO_PIN_8,
        (seg & 0x10) ?
        GPIO_PIN_SET : GPIO_PIN_RESET
    );

    // Segment f
    HAL_GPIO_WritePin(
        GPIOC, GPIO_PIN_9,
        (seg & 0x20) ?
        GPIO_PIN_SET : GPIO_PIN_RESET
    );

    // Segment g
    HAL_GPIO_WritePin(
        GPIOC, GPIO_PIN_10,
        (seg & 0x40) ?
        GPIO_PIN_SET : GPIO_PIN_RESET
    );

    // Decimal Point (dp)
    HAL_GPIO_WritePin(
        GPIOC, GPIO_PIN_11,
        (seg & 0x80) ?
        GPIO_PIN_SET : GPIO_PIN_RESET
    );

    // 切換下一個掃描位置
    scan_cnt++;

    if (scan_cnt >= 4)
    {
        scan_cnt = 0;
    }
}


//==================================================
// UART DMA 接收中斷 Callback
//==================================================
void HAL_UARTEx_RxEventCallback(
    UART_HandleTypeDef *huart,
    uint16_t Size)
{
    if ((huart == &huart1) &&
        (huart->RxEventType != HAL_UART_RXEVENT_HT))
    {
        if (Size > 0 && Size <= sizeof(uart_temp))
        {
            // 解析 ESP32 傳送的時間
            UART_Process(uart_temp, Size);
        }

        // 重新啟動 DMA 接收
        UART_Start_Receive();
    }
}


//==================================================
// Timer6 中斷 Callback
//==================================================
void HAL_TIM_PeriodElapsedCallback(
    TIM_HandleTypeDef *htim)
{
    if (htim == &htim6)
    {
        Display_Output();
    }
}

/* USER CODE END 4 */

/**
  * @brief  This function is executed in case of error occurrence.
  * @retval None
  */
void Error_Handler(void)
{
  /* USER CODE BEGIN Error_Handler_Debug */

    __disable_irq();

    while (1)
    {
    }

  /* USER CODE END Error_Handler_Debug */
}
#ifdef USE_FULL_ASSERT
/**
  * @brief  Reports the name of the source file and the source line number
  *         where the assert_param error has occurred.
  * @param  file: pointer to the source file name
  * @param  line: assert_param error line source number
  * @retval None
  */
void assert_failed(uint8_t *file, uint32_t line)
{
  /* USER CODE BEGIN 6 */

  /* USER CODE END 6 */
}
#endif /* USE_FULL_ASSERT */
