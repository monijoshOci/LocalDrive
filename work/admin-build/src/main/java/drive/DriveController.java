package drive;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
class DriveController {
    private final DriveStorage drive;
    private final Accounts accounts;

    DriveController(DriveStorage drive, Accounts accounts) {
        this.drive = drive;
        this.accounts = accounts;
    }

    @GetMapping("/login")
    String login() { return "login"; }

    @GetMapping("/")
    String home(Principal user) {
        return "redirect:/folders/" + drive.root(user.getName()).id();
    }

    @GetMapping("/folders/{id}")
    String folder(@PathVariable String id, Principal user, Model model) {
        String owner = user.getName();
        var current = drive.ownedEntry(owner, id, "folder");
        model.addAttribute("username", owner);
        model.addAttribute("account", accounts.find(owner));
        model.addAttribute("current", current);
        model.addAttribute("trail", drive.breadcrumbs(owner, current));
        model.addAttribute("entries", drive.children(owner, current));
        return "folder";
    }

    @PostMapping("/folders/{id}/files")
    String upload(@PathVariable String id, @RequestParam(defaultValue = "") String subfolder,
                  @RequestParam MultipartFile file, @AuthenticationPrincipal Accounts.Identity user,
                  RedirectAttributes messages) throws IOException {
        String destination = drive.upload(user, id, subfolder, file);
        messages.addFlashAttribute("uploaded", file.getOriginalFilename());
        return "redirect:/folders/" + destination;
    }

    @GetMapping("/files/{id}")
    ResponseEntity<FileSystemResource> download(@PathVariable String id, Principal user) {
        var file = drive.ownedEntry(user.getName(), id, "file");
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM).contentLength(file.bytes())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(file.name(), StandardCharsets.UTF_8).build().toString())
                .body(new FileSystemResource(drive.content(file)));
    }

    @ExceptionHandler(ResponseStatusException.class)
    String rejected(ResponseStatusException ex, HttpServletResponse response, Model model) {
        response.setStatus(ex.getStatusCode().value());
        model.addAttribute("message", ex.getReason() == null ? "We couldn’t find that item." : ex.getReason());
        return "problem";
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    String tooLarge(HttpServletResponse response, Model model) {
        response.setStatus(HttpStatus.CONTENT_TOO_LARGE.value());
        model.addAttribute("message", "Choose a file of 100 MiB or less.");
        return "problem";
    }
}
