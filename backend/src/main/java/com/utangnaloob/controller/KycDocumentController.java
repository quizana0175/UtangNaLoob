package com.utangnaloob.controller;

import com.utangnaloob.entity.User;
import com.utangnaloob.repository.UserRepository;
import com.utangnaloob.service.DocumentStorageService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.*;

import java.nio.file.Files;

/**
 * NFR-S5 (Data Privacy Act Compliance):
 * Serves locally stored KYC documents exclusively to authenticated Underwriters, Admins,
 * or the document's owning Borrower.
 */
@RestController
@RequestMapping("/api/kyc/documents")
public class KycDocumentController {

    @Autowired
    private DocumentStorageService documentStorageService;

    @Autowired
    private UserRepository userRepository;

    /** Documents stored privately in Cloudinary, streamed through the backend after the same access check. */
    @GetMapping("/cloudinary/{ref}")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<byte[]> getCloudinaryDocument(@PathVariable String ref, Authentication authentication) {
        boolean isStaff = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(a -> "ROLE_UNDERWRITER".equals(a) || "ROLE_ADMIN".equals(a));
        User currentUser = userRepository.findByEmail(authentication.getName())
                .orElseThrow(() -> new SecurityException("Authenticated user not found."));
        DocumentStorageService.CloudDocument doc =
                documentStorageService.openCloudinaryDocument(ref, currentUser.getId(), isStaff);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(doc.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + doc.fileName() + "\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(doc.bytes());
    }

    @GetMapping("/{filename:.+}")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<Resource> getKycDocument(
            @PathVariable String filename,
            Authentication authentication) {

        boolean isStaff = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(a -> "ROLE_UNDERWRITER".equals(a) || "ROLE_ADMIN".equals(a));

        if (!isStaff) {
            User currentUser = userRepository.findByEmail(authentication.getName())
                    .orElseThrow(() -> new SecurityException("Authenticated user not found."));
            String expectedPrefix = "u" + currentUser.getId() + "_";
            if (!filename.startsWith(expectedPrefix)) {
                throw new SecurityException("Unauthorized access to another borrower's KYC document.");
            }
        }

        Resource resource = documentStorageService.loadLocalDocument(filename);
        String contentType = "application/octet-stream";
        try {
            String probed = Files.probeContentType(resource.getFile().toPath());
            if (probed != null) {
                contentType = probed;
            } else if (filename.toLowerCase().endsWith(".pdf")) {
                contentType = "application/pdf";
            } else if (filename.toLowerCase().endsWith(".png")) {
                contentType = "image/png";
            } else if (filename.toLowerCase().endsWith(".jpg") || filename.toLowerCase().endsWith(".jpeg")) {
                contentType = "image/jpeg";
            }
        } catch (Exception ignored) {
        }

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(contentType))
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + filename + "\"")
                .body(resource);
    }
}
