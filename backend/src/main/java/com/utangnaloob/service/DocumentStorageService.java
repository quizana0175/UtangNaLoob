package com.utangnaloob.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;

/**
 * FR-006 / FR-007 / NFR-S5:
 * Validates KYC documents (JPEG, PNG, PDF; max 5MB) and streams them to Cloudinary Cloud Storage
 * when configured, or stores them in an authenticated private local vault (/api/kyc/documents/{filename}).
 */
@Service
public class DocumentStorageService {

    private static final Logger logger = LoggerFactory.getLogger(DocumentStorageService.class);
    private static final long MAX_FILE_SIZE_BYTES = 5L * 1024L * 1024L; // 5MB per FR-006
    private static final Set<String> ALLOWED_CONTENT_TYPES = Set.of(
            "image/jpeg",
            "image/jpg",
            "image/png",
            "application/pdf"
    );

    @Value("${cloudinary.cloud-name:}")
    private String cloudName;

    @Value("${cloudinary.api-key:}")
    private String apiKey;

    @Value("${cloudinary.api-secret:}")
    private String apiSecret;

    @Value("${kyc.upload.dir:uploads/kyc}")
    private String localUploadDir;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    public boolean isCloudinaryConfigured() {
        return cloudName != null && !cloudName.isBlank()
                && apiKey != null && !apiKey.isBlank()
                && apiSecret != null && !apiSecret.isBlank();
    }

    public Map<String, Object> uploadKycDocument(MultipartFile file, Long userId, String docCategory) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Please select a document file to upload.");
        }
        if (file.getSize() > MAX_FILE_SIZE_BYTES) {
            throw new IllegalArgumentException("File exceeds the 5MB maximum size limit.");
        }

        String contentType = file.getContentType() != null ? file.getContentType().toLowerCase() : "";
        String originalName = file.getOriginalFilename() != null ? file.getOriginalFilename() : "document";
        String lowerName = originalName.toLowerCase();
        boolean validExt = lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg")
                || lowerName.endsWith(".png") || lowerName.endsWith(".pdf");

        if (!ALLOWED_CONTENT_TYPES.contains(contentType) && !validExt) {
            throw new IllegalArgumentException("Unsupported file format. Only JPEG, PNG, and PDF files are accepted.");
        }

        if (isCloudinaryConfigured()) {
            try {
                return uploadToCloudinary(file, userId, docCategory);
            } catch (Exception e) {
                logger.warn("Cloudinary upload failed ({}), falling back to authenticated local vault.", e.getMessage());
            }
        }

        return storeLocally(file, userId, docCategory, contentType);
    }

    private Map<String, Object> uploadToCloudinary(MultipartFile file, Long userId, String docCategory) throws Exception {
        long timestamp = System.currentTimeMillis() / 1000L;
        String folder = "utangnaloob/kyc/user_" + userId;
        String publicId = docCategory.toLowerCase() + "_" + UUID.randomUUID().toString().substring(0, 8);

        String toSign = "folder=" + folder + "&public_id=" + publicId + "&timestamp=" + timestamp + apiSecret.trim();
        MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        byte[] digest = sha1.digest(toSign.getBytes(StandardCharsets.UTF_8));
        String signature = HexFormat.of().formatHex(digest);

        String boundary = "----UtangNaLoobBoundary" + UUID.randomUUID().toString().replace("-", "");
        ByteArrayOutputStream baos = new ByteArrayOutputStream();

        writeFormField(baos, boundary, "api_key", apiKey.trim());
        writeFormField(baos, boundary, "timestamp", String.valueOf(timestamp));
        writeFormField(baos, boundary, "folder", folder);
        writeFormField(baos, boundary, "public_id", publicId);
        writeFormField(baos, boundary, "signature", signature);
        writeFileField(baos, boundary, "file", file.getOriginalFilename(),
                file.getContentType() != null ? file.getContentType() : "application/octet-stream",
                file.getBytes());
        baos.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));

        String uploadUrl = "https://api.cloudinary.com/v1_1/" + cloudName.trim() + "/auto/upload";
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(uploadUrl))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(baos.toByteArray()))
                .build();

        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IllegalStateException("Cloudinary API returned HTTP " + resp.statusCode() + ": " + resp.body());
        }

        JsonNode json = objectMapper.readTree(resp.body());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("url", json.path("secure_url").asText());
        result.put("publicId", json.path("public_id").asText());
        result.put("storageProvider", "CLOUDINARY");
        result.put("contentType", file.getContentType());
        result.put("fileName", file.getOriginalFilename());
        return result;
    }

    private Map<String, Object> storeLocally(MultipartFile file, Long userId, String docCategory, String contentType) {
        try {
            Path dir = Paths.get(localUploadDir).toAbsolutePath().normalize();
            Files.createDirectories(dir);

            String ext = ".png";
            String orig = file.getOriginalFilename() != null ? file.getOriginalFilename().toLowerCase() : "";
            if (orig.endsWith(".pdf") || contentType.contains("pdf")) {
                ext = ".pdf";
            } else if (orig.endsWith(".jpg") || orig.endsWith(".jpeg") || contentType.contains("jpeg")) {
                ext = ".jpg";
            }

            String safeCat = docCategory != null ? docCategory.replaceAll("[^A-Za-z0-9_-]", "") : "doc";
            String storedFilename = "u" + userId + "_" + safeCat + "_" + UUID.randomUUID().toString().substring(0, 10) + ext;
            Path target = dir.resolve(storedFilename).normalize();
            if (!target.startsWith(dir)) {
                throw new SecurityException("Invalid document storage path.");
            }
            Files.write(target, file.getBytes());

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("url", "/api/kyc/documents/" + storedFilename);
            result.put("publicId", "local:" + storedFilename);
            result.put("storageProvider", "SECURE_LOCAL");
            result.put("contentType", contentType);
            result.put("fileName", file.getOriginalFilename());
            return result;
        } catch (IOException e) {
            throw new RuntimeException("Failed to store KYC document securely: " + e.getMessage(), e);
        }
    }

    public Resource loadLocalDocument(String filename) {
        try {
            if (filename == null || filename.contains("..") || filename.contains("/") || filename.contains("\\")) {
                throw new SecurityException("Invalid filename.");
            }
            Path dir = Paths.get(localUploadDir).toAbsolutePath().normalize();
            Path filePath = dir.resolve(filename).normalize();
            if (!filePath.startsWith(dir) || !Files.exists(filePath)) {
                throw new IllegalArgumentException("KYC document not found.");
            }
            return new UrlResource(filePath.toUri());
        } catch (IOException e) {
            throw new RuntimeException("Unable to read document: " + e.getMessage(), e);
        }
    }

    private void writeFormField(ByteArrayOutputStream out, String boundary, String name, String value) throws IOException {
        String part = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n"
                + value + "\r\n";
        out.write(part.getBytes(StandardCharsets.UTF_8));
    }

    private void writeFileField(ByteArrayOutputStream out, String boundary, String fieldName,
                                String fileName, String contentType, byte[] bytes) throws IOException {
        String safeFile = fileName != null ? fileName.replace("\"", "") : "upload.bin";
        String header = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"" + fieldName + "\"; filename=\"" + safeFile + "\"\r\n"
                + "Content-Type: " + contentType + "\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
        out.write("\r\n".getBytes(StandardCharsets.UTF_8));
    }
}
