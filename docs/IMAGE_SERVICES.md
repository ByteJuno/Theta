# 图像模型和参考图

在设置的模型连接里启用图像模型，再到图像生成页选择默认模型。每个选项会列出可选档位和参考图上限。切换模型后，不适用的默认值按自动处理。工具显式指定不支持的尺寸或参考图数量时会在请求前返回错误。

| 连接 | 如何选择请求格式 |
| --- | --- |
| OpenAI 兼容 | 默认使用连接原路径下的 images/generations 和 images/edits。第三方代理沿用该格式，模型同名也不会跳到官方地址。 |
| Gemini | 使用连接的 Gemini 协议。 |
| xAI | 在 api.x.ai 使用 grok-imagine 系列，编辑以 JSON 提交参考图。 |
| 豆包 | 在 ark.cn-beijing.volces.com 或 ark.ap-southeast.bytepluses.com 使用 Seedream，生成和编辑共用接口。 |
| 千问 | 在 DashScope 的国内、国际或美国站使用 qwen-image 系列和标准连接地址，使用同域多模态接口。 |
| 硅基流动 | 在 api.siliconflow.cn 或 api.siliconflow.com 使用图像模型，带 edit、kontext 或 img2img 标识的模型最多接受一张参考图。 |

实际可用能力以服务商的模型版本、账户和地区为准。选择较高档位可能增加费用，OpenAI 兼容模型的档位表示画质偏好。部分编辑模型会自行决定输出比例。参考图和提示词都会发送给选定的服务商。下载生成结果时使用独立客户端，不附带模型密钥。超过会话像素预算的生成结果会缩小，仍受下载和存储上限限制。用户上传的图片仍按原有规则校验。
