# Google Vertex AI

在服务商中添加 Google Vertex AI。预设使用 Gemini 协议，模型仅作建议。选择当前账号和区域提供的模型，也可以手动填写模型 ID。进入单个对话模型的测试页发起真实请求，可能计费。通用 Gemini 模型列表在这里不可用。

- Express 使用 Google Cloud Express API 密钥，访问全球地址。
- 云项目使用项目 ID 或项目编号和区域。可选 global、us、eu 或 us-central1 等单区域。填写账号提供的 OAuth 访问令牌，不带 Bearer 前缀。应用不保存刷新令牌，到期后需手动更新。
- 编辑器用项目和区域生成官方地址。变更范围会清空输入中的凭据，已保存凭据只在相同地址复用。
- 对话和原生 Gemini 图片生成使用相同的项目范围和认证方式。

参阅 [Express API](https://docs.cloud.google.com/gemini-enterprise-agent-platform/reference/express-mode/api-reference) 和 [Google Cloud 接口地址](https://docs.cloud.google.com/gemini/platform/machine-learning/general/googleapi-access-methods)。
