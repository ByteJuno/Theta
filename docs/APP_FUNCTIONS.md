# 跨应用函数

在「设备权限」里分别打开查找和执行。关闭查找会同时清除执行开关。系统仍会检查调用方资格、目标应用和函数状态，设置页的开关不能授予系统资格。

- Android 16 及以上注册 `app_functions` 和 `app_function_execute`。旧系统不注册，也不展示开关。
- Android 17 通过公开的 [AppFunctionManager](https://developer.android.com/reference/android/app/appfunctions/AppFunctionManager) 搜索全局函数。用 `package` 筛选，指定 `function_id` 时返回该函数的元数据。可用 query 按应用名称、包名、函数 ID、模式名称与类别查找。空格分词，每个词都须匹配。指定精确函数 ID 时不使用关键词。最多检查系统返回的前 4096 条。关键词检索先排序再取最多 64 条，完整函数 ID、井号后的短名和包名精确匹配优先，同级按包名和函数 ID 排序。无关键词时保留系统顺序。长列表只保留完整条目，出现 `truncated` 时可按包名或更具体的关键词缩小范围。
- Android 16 或系统拒绝完整发现时，仅展示声明了受系统绑定权限保护的可见服务，关键词仅匹配应用名称和包名。已知包名和函数 ID 时可以尝试检查启用状态。列表为空不代表没有安装相关应用。
- 仅允许交互会话。执行前核对目标包、函数 ID 和全部参数，每次单独确认。支持字符串、布尔、整数、有限浮点数、嵌套对象与非空同类数组。参数 JSON 最多 8192 个 UTF-16 单元。暂不支持需要附件、特定嵌套类型名或交互会话令牌的函数。
- 在调用系统之前再次确认启用状态及权限。调用超时会请求取消，已提交但无法确认的操作返回未知状态。请先到目标应用核查，避免重复修改。返回值有长度和深度上限，忽略二进制数据和非有限浮点数。
- 使用 Android 当前用户的系统接口，不代替系统授权。运行时访问限制以 [Android 权限说明](https://developer.android.com/reference/android/Manifest.permission#EXECUTE_APP_FUNCTIONS) 和实际系统响应为准。
