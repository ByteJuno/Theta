# 图像模型和参考图

在「设置 → 服务商与模型」启用图像模型，再到「设置 → 生图设置」选择默认模型。页面按模型能力显示可用档位和参考图上限。切换模型后，不适用的默认值按自动处理。工具显式指定不支持的尺寸或参考图数量时会在请求前返回错误。在「设置 → 生图画廊」可跨会话查找和预览结果。

| 连接 | 如何选择请求格式 |
| --- | --- |
| OpenAI 兼容 | 默认使用连接原路径下的 images/generations 和 images/edits。第三方代理沿用该格式，模型同名也不会跳到官方地址。 |
| Gemini | 使用连接的 Gemini 协议。 |
| xAI | 在 api.x.ai 使用 grok-imagine 系列，编辑以 JSON 提交参考图。 |
| 豆包 | 在 ark.cn-beijing.volces.com 或 ark.ap-southeast.bytepluses.com 使用 Seedream，生成和编辑共用接口。 |
| 千问 | 在 DashScope 的国内、国际、美国站或百炼业务空间专属域名使用 qwen-image 系列和标准连接地址，请求发往同域多模态接口。 |
| 硅基流动 | 国内站 api.siliconflow.cn 用 images 对象数组传入参考图，国际站 api.siliconflow.com 沿用单图 image 字段。 |

千问图像设置区分仅生成、仅编辑和两者皆可。旧版 qwen-image-edit 需要 1 张参考图，edit-plus 需要 1 至 3 张。2.0 和 3.0 系列可直接生成，也可带最多 3 张参考图。2.1 和 3.5 系列仍受 Theta 每次最多 4 张的限制。这些通用生成与编辑模型还提供 3:2 和 2:3。选 2K 并使用自动比例编辑时，根据最后一张参考图的比例计算尺寸，长边不超过 3072 像素，宽高按 16 对齐。自动档和 1K 的自动比例交给服务端处理。模型是否已在对应地域上线或下线，请查阅[百炼图像生成与编辑接口](https://help.aliyun.com/zh/model-studio/qwen-image-generation-and-editing-api-reference)。

[硅基流动国内站](https://docs.siliconflow.cn/docs/api/images-generations-post)的 Qwen/Qwen-Image-Edit 需要一张参考图，-2509 版支持一至三张。两者尺寸由服务端决定，设置页只提供自动选项。Kolors 可选一张参考图，SenseNova-U1.6-8B-MoT 最多四张。MOSS-Image 和 SenseNova 使用各自的固定尺寸表。切换站点不会转发此前的请求或重试扣费。[国际站](https://docs.siliconflow.com/en/api-reference/images/images-generations)按单独的接口约定提交。

若缺少必需的参考图、超出模型参考图上限或明确指定了不支持的尺寸，聊天卡会说明原因。此时不会读取参考文件、发出请求或占用本次调用的提交记录。

实际可用能力以服务商的模型版本、账户和地区为准。选择较高档位可能增加费用，OpenAI 兼容模型的档位表示画质偏好。部分编辑模型会自行决定输出比例。参考图和提示词都会发送给选定的服务商。下载生成结果时使用独立客户端，不附带模型密钥。超过会话像素预算的生成结果会缩小，仍受下载和存储上限限制。用户上传的图片仍按原有规则校验。
