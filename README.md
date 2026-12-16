# ModelService

独立模型服务宿主。当前承载语义（MiniLM intent/slots + bge embedding），与 Voice 声音域完全分离。

## 模块

- `model-api`：AIDL + `SemanticClient` + `SemanticContracts` / `SemanticStatus`，产出 `model-api-1.0.0.aar`。
- `model-semantic`：`SemanticService`、`SemanticModelPack`、`OnnxTextEmbedder`、`BertWordPieceTokenizer`、`HtpEnvironment`。
- `app`：宿主 APK，applicationId `com.test.modelservice`。

## 构建

```powershell
Set-Location D:\workspace_studio\ModelService
.\gradlew.bat :app:assembleDebug --console=plain
.\gradlew.bat :model-api:buildAar --console=plain
```

## 安装顺序

1. 语义模型包 `com.test.models.semantic`（versionCode 2）
2. `ModelService`（本工程）
3. UNA

## 服务契约

- 组件：`com.test.modelservice/com.test.modelservice.semantic.SemanticService`
- action：`com.test.modelservice.action.BIND_SEMANTIC`
- 进程：`:semantic`
- 模型包：`com.test.models.semantic`

## 运行时

- ORT 1.27.0：`model-semantic/src/main/jniLibs/arm64-v8a/libonnxruntime.so` 由本宿主自带，不依赖 Voice。
- QNN HTP：`libQnnCpu.so` / `libQnnHtp.so` / `libQnnHtpV73Skel.so` / `libQnnHtpV73Stub.so` / `libQnnSystem.so`。
- 模型包缺失时服务返回 `ERR_NO_MODEL`，UNA 回退关键词/拼音匹配。
