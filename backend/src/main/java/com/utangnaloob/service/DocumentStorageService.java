package com.utangnaloob.service;

import com.utangnaloob.exception.ExternalServiceException;
import com.utangnaloob.exception.ResourceNotFoundException;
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

    @Autowired
    private HttpClient httpClient;

    @Value("${cloudinary.api.base-url:https://api.cloudinary.com}")
    private String cloudinaryApiBaseUrl;

    /** Per-request (read) timeout for calls to the external API. */
    @Value("${external.http.read-timeout-ms:10000}")
    private long readTimeoutMs;

    /** Uploads carry up to 5 MB, so they get longer than ordinary API calls. */
    @Value("${cloudinary.upload.timeout-ms:30000}")
    private long uploadTimeoutMs;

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

        // type=private: the file can only be fetched with a signed, expiring download URL (NFR-S5),
        // which the backend creates after checking who is asking (see openCloudinaryDocument).
        String signature = cloudinarySignature("folder=" + folder + "&public_id=" + publicId
                + "&timestamp=" + timestamp + "&type=private");

        String boundary = "----UtangNaLoobBoundary" + UUID.randomUUID().toString().replace("-", "");
        ByteArrayOutputStream baos = new ByteArrayOutputStream();

        writeFormField(baos, boundary, "api_key", apiKey.trim());
        writeFormField(baos, boundary, "timestamp", String.valueOf(timestamp));
        writeFormField(baos, boundary, "folder", folder);
        writeFormField(baos, boundary, "public_id", publicId);
        writeFormField(baos, boundary, "type", "private");
        writeFormField(baos, boundary, "signature", signature);
        writeFileField(baos, boundary, "file", file.getOriginalFilename(),
                file.getContentType() != null ? file.getContentType() : "application/octet-stream",
                file.getBytes());
        baos.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));

        String uploadUrl = cloudinaryApiBaseUrl + "/v1_1/" + cloudName.trim() + "/auto/upload";
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(uploadUrl))
                .timeout(Duration.ofMillis(uploadTimeoutMs))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(baos.toByteArray()))
                .build();

        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            logger.error("Cloudinary upload failed: HTTP {} {}", resp.statusCode(), abbreviate(resp.body()));
            throw new IllegalStateException("Cloudinary API returned HTTP " + resp.statusCode());
        }

        JsonNode json = objectMapper.readTree(resp.body());
        Map<String, Object> result = new LinkedHashMap<>();
        String storedPublicId = json.path("public_id").asText();
        String resourceType = json.path("resource_type").asText("image");
        String format = json.path("format").asText("");
        String ref = Base64.getUrlEncoder().withoutPadding().encodeToString(
                (resourceType + "|" + format + "|" + storedPublicId).getBytes(StandardCharsets.UTF_8));
        // Not the public secure_url: documents are served only through the authenticated backend endpoint.
        result.put("url", "/api/kyc/documents/cloudinary/" + ref);
        result.put("publicId", storedPublicId);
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
                throw new ResourceNotFoundException("KYC document not found.");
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

    /** A private Cloudinary document, fetched for an authorised viewer. */
    public record CloudDocument(byte[] bytes, String contentType, String fileName) {
    }

    /**
     * Opens a document stored privately in Cloudinary. ref is the value in the document's URL:
     * base64url("resource_type|format|public_id"). Borrowers may only open files in their own user_<id> folder.
     */
    public CloudDocument openCloudinaryDocument(String ref, Long requesterUserId, boolean isStaff) {
        String decoded;
        try {
            decoded = new String(Base64.getUrlDecoder().decode(ref), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new ResourceNotFoundException("KYC document not found.");
        }
        String[] parts = decoded.split("\\|", 3);
        if (parts.length != 3 || !parts[0].matches("image|raw|video") || !parts[1].matches("[a-z0-9]{0,10}")
                || !parts[2].startsWith("utangnaloob/kyc/user_")) {
            throw new ResourceNotFoundException("KYC document not found.");
        }
        String resourceType = parts[0];
        String format = parts[1];
        String publicId = parts[2];
        if (!isStaff && !publicId.startsWith("utangnaloob/kyc/user_" + requesterUserId + "/")) {
            throw new SecurityException("Unauthorized access to another borrower's KYC document.");
        }
        if (!isCloudinaryConfigured()) {
            throw new ExternalServiceException("Cloudinary",
                    "Document storage is not available right now. Please try again later.", null);
        }

        long timestamp = System.currentTimeMillis() / 1000L;
        long expiresAt = timestamp + 300;
        String signed = "expires_at=" + expiresAt + (format.isEmpty() ? "" : "&format=" + format)
                + "&public_id=" + publicId + "&timestamp=" + timestamp + "&type=private";
        String url = cloudinaryApiBaseUrl + "/v1_1/" + cloudName.trim() + "/" + resourceType + "/download?"
                + "api_key=" + enc(apiKey.trim())
                + "&expires_at=" + expiresAt
                + (format.isEmpty() ? "" : "&format=" + enc(format))
                + "&public_id=" + enc(publicId)
                + "&timestamp=" + timestamp
                + "&type=private"
                + "&signature=" + cloudinarySignature(signed);
        try {
            HttpRequest req = HttpRequest.newBuilder().uri(URI.create(url))
                    .timeout(Duration.ofMillis(uploadTimeoutMs)).GET().build();
            HttpResponse<byte[]> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofByteArray());
            if (resp.statusCode() == 404) {
                throw new ResourceNotFoundException("KYC document not found.");
            }
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                logger.error("Cloudinary download failed for {}: HTTP {}", publicId, resp.statusCode());
                throw new ExternalServiceException("Cloudinary",
                        "The document could not be loaded from storage. Please try again later.", null);
            }
            String contentType = "pdf".equals(format) ? "application/pdf"
                    : "png".equals(format) ? "image/png"
                    : ("jpg".equals(format) || "jpeg".equals(format)) ? "image/jpeg"
                    : "application/octet-stream";
            String fileName = publicId.substring(publicId.lastIndexOf('/') + 1) + (format.isEmpty() ? "" : "." + format);
            return new CloudDocument(resp.body(), contentType, fileName);
        } catch (java.io.IOException e) {
            logger.error("Cloudinary download failed for {}: {}", publicId, e.toString());
            throw new ExternalServiceException("Cloudinary",
                    "The document could not be loaded from storage. Please try again later.", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ExternalServiceException("Cloudinary",
                    "The document could not be loaded from storage. Please try again later.", e);
        }
    }

    private String cloudinarySignature(String sortedParams) {
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            return HexFormat.of().formatHex(sha1.digest((sortedParams + apiSecret.trim()).getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String enc(String v) {
        return java.net.URLEncoder.encode(v, StandardCharsets.UTF_8);
    }

    private static String abbreviate(String body) {
        return body == null ? "" : body.length() > 300 ? body.substring(0, 300) + "..." : body;
    }
}
