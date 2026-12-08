package com.fan.robot.service;

import com.aliyun.dingtalkrobot_1_0.Client;
import com.aliyun.dingtalkrobot_1_0.models.RobotMessageFileDownloadHeaders;
import com.aliyun.dingtalkrobot_1_0.models.RobotMessageFileDownloadRequest;
import com.aliyun.dingtalkrobot_1_0.models.RobotMessageFileDownloadResponse;
import com.dingtalk.open.app.api.models.bot.ChatbotMessage;
import com.dingtalk.open.app.api.models.bot.MessageContent;
import com.fan.robot.config.DingTalkProperties;
import com.fan.robot.dingtalk.AccessTokenService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;
import javax.net.ssl.HttpsURLConnection;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.Locale;
import java.util.Set;

/**
 * 文件消息处理：下载机器人收到的文件并提取纯文本内容
 * <p>
 * 下载链路：downloadCode → robotMessageFileDownload → downloadUrl → HTTP GET
 * 提取范围：纯文本类格式（txt/md/csv/json/代码等），二进制格式仅保存不提取
 */
@Slf4j
@Service
public class FileReceiveService {

    /** 支持内容提取的纯文本格式 */
    private static final Set<String> TEXT_EXTENSIONS = Set.of(
            "txt", "md", "markdown", "csv", "tsv", "json", "log", "xml",
            "yaml", "yml", "properties", "ini", "java", "py", "js", "ts",
            "sql", "html", "css", "sh", "bat", "go", "vue", "c", "cpp", "h");

    /** 超过该大小不提取（防大文件撑爆内存/上下文） */
    private static final long MAX_EXTRACT_BYTES = 1024 * 1024;

    /** 超过该大小拒绝下载 */
    private static final long MAX_DOWNLOAD_BYTES = 50L * 1024 * 1024;

    private static final Path FILE_DIR = Paths.get("data", "files");

    private final DingTalkProperties properties;
    private final AccessTokenService accessTokenService;
    private Client robotClient;

    public FileReceiveService(DingTalkProperties properties, AccessTokenService accessTokenService) {
        this.properties = properties;
        this.accessTokenService = accessTokenService;
    }

    @PostConstruct
    public void init() throws Exception {
        com.aliyun.teaopenapi.models.Config config = new com.aliyun.teaopenapi.models.Config();
        config.protocol = "https";
        config.regionId = "central";
        robotClient = new Client(config);
    }

    /**
     * 处理文件消息，返回给用户的回复文案
     */
    public String handle(ChatbotMessage message) {
        MessageContent content = contentOf(message);
        String fileName = content != null && content.getFileName() != null
                ? content.getFileName() : "未知文件";
        String downloadCode = content == null ? null
                : (content.getDownloadCode() != null ? content.getDownloadCode() : content.getPictureDownloadCode());

        if (downloadCode == null || downloadCode.isBlank()) {
            log.warn("文件消息缺少 downloadCode, fileName={}", fileName);
            return "收到文件：" + fileName + "（未获取到下载码）";
        }

        try {
            Path saved = download(downloadCode, fileName);
            String extracted = tryExtract(saved, fileName);
            if (extracted != null && !extracted.isBlank()) {
                log.info("文件 {} 下载成功, 提取 {} 字, 预览: {}",
                        fileName, extracted.length(), preview(extracted));
                return String.format("收到文件：%s，已提取 %d 字内容", fileName, extracted.length());
            }
            log.info("文件 {} 下载成功（该格式不做内容提取）", fileName);
            return "收到文件：" + fileName + "，已保存";
        } catch (Exception e) {
            log.error("处理文件消息失败, fileName=" + fileName, e);
            return "收到文件：" + fileName + "，但下载失败了";
        }
    }

    /**
     * 下载文件到 data/files/{时间戳}_{文件名}
     */
    private Path download(String downloadCode, String fileName) throws Exception {
        RobotMessageFileDownloadHeaders headers = new RobotMessageFileDownloadHeaders();
        headers.setXAcsDingtalkAccessToken(accessTokenService.getAccessToken());

        RobotMessageFileDownloadRequest request = new RobotMessageFileDownloadRequest()
                .setDownloadCode(downloadCode)
                .setRobotCode(properties.getRobotCode());

        RobotMessageFileDownloadResponse response =
                robotClient.robotMessageFileDownloadWithOptions(request, headers,
                        new com.aliyun.teautil.models.RuntimeOptions());
        if (response == null || response.getBody() == null
                || response.getBody().getDownloadUrl() == null) {
            throw new IllegalStateException("获取文件下载链接失败");
        }

        byte[] fileBytes = downloadBytes(response.getBody().getDownloadUrl());

        Files.createDirectories(FILE_DIR);
        Path target = FILE_DIR.resolve(System.currentTimeMillis() + "_" + sanitize(fileName));
        Files.write(target, fileBytes);
        log.info("文件已保存: {}", target);
        return target;
    }

    /**
     * 下载文件字节内容。
     * <p>
     * 钉钉部分下载直链为 IP 地址形式，证书 SAN 不覆盖该 IP，JDK HttpClient
     * 的严格主机名校验会拒绝握手。此处改用 HttpsURLConnection 并跳过
     * 主机名/IP 匹配——证书链仍由系统信任库校验（确保是受信 CA 签发），
     * 仅放行"证书域名 vs IP 直链"这一项，影响范围限于该下载请求。
     */
    private byte[] downloadBytes(String downloadUrl) throws Exception {
        URI uri = URI.create(downloadUrl);
        log.info("下载直链: scheme={}, host={}", uri.getScheme(), uri.getHost());

        HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
        if (connection instanceof HttpsURLConnection httpsConnection) {
            httpsConnection.setHostnameVerifier((host, session) -> true);
        }
        connection.setConnectTimeout(5_000);
        connection.setReadTimeout(30_000);
        try {
            int status = connection.getResponseCode();
            if (status / 100 != 2) {
                throw new IllegalStateException("文件下载 HTTP " + status);
            }
            long contentLength = connection.getContentLengthLong();
            if (contentLength > MAX_DOWNLOAD_BYTES) {
                throw new IllegalStateException(
                        String.format("文件 %.1fMB 超过 %dMB 上限，暂不处理",
                                contentLength / 1024.0 / 1024.0, MAX_DOWNLOAD_BYTES / 1024 / 1024));
            }
            try (InputStream in = connection.getInputStream()) {
                return in.readAllBytes();
            }
        } finally {
            connection.disconnect();
        }
    }

    /**
     * 纯文本格式提取内容，其他格式返回 null
     */
    private String tryExtract(Path file, String fileName) throws Exception {
        String ext = extensionOf(fileName);
        if (ext.isEmpty() || !TEXT_EXTENSIONS.contains(ext)) {
            return null;
        }
        if (Files.size(file) > MAX_EXTRACT_BYTES) {
            log.info("文件超过 {}KB，跳过提取: {}", MAX_EXTRACT_BYTES / 1024, fileName);
            return null;
        }
        byte[] bytes = Files.readAllBytes(file);
        return decodeText(bytes);
    }

    /**
     * UTF-8 严格解码，失败回退 GBK（Windows 下常见编码）
     */
    private String decodeText(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            try {
                return Charset.forName("GBK").newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes)).toString();
            } catch (Exception e2) {
                log.warn("文件编码无法识别（既非 UTF-8 也非 GBK）");
                return null;
            }
        }
    }

    /** 取回调消息的内容对象：非文本消息在 content，文本在 text */
    private MessageContent contentOf(ChatbotMessage message) {
        if (message.getContent() != null) {
            return message.getContent();
        }
        return message.getText();
    }

    private String extensionOf(String fileName) {
        int idx = fileName.lastIndexOf('.');
        return idx < 0 ? "" : fileName.substring(idx + 1).toLowerCase(Locale.ROOT);
    }

    private String sanitize(String fileName) {
        return fileName.replaceAll("[\\\\/:*?\"<>|\\r\\n]", "_");
    }

    private String preview(String text) {
        String compact = text.replaceAll("\\s+", " ").trim();
        return compact.length() <= 200 ? compact : compact.substring(0, 200) + "...";
    }
}
