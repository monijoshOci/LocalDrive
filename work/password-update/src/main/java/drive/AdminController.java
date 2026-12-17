package drive;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/admin")
class AdminController {
    private final Accounts accounts;

    AdminController(Accounts accounts) {
        this.accounts = accounts;
    }

    @ModelAttribute("viewer")
    String viewer(@AuthenticationPrincipal Accounts.Identity actor) {
        return actor.getUsername();
    }

    @GetMapping
    String dashboard(Model model) {
        var users = accounts.all();
        long active = users.stream().filter(Accounts.Account::active).count();
        model.addAttribute("users", users);
        model.addAttribute("active", active);
        model.addAttribute("inactive", users.size() - active);
        model.addAttribute("total", Accounts.sizeLabel(users.stream().mapToLong(Accounts.Account::used).sum()));
        return "admin";
    }

    @GetMapping("/create")
    String createForm() {
        return "create-user";
    }

    @PostMapping("/users")
    String create(@AuthenticationPrincipal Accounts.Identity actor, @RequestParam String username,
                  @RequestParam String password, @RequestParam String limit, RedirectAttributes messages) {
        try {
            accounts.create(actor, username, password, limit);
            messages.addFlashAttribute("notice", "Created " + username + ". They can sign in now.");
            return "redirect:/admin";
        } catch (IllegalArgumentException invalid) {
            messages.addFlashAttribute("error", invalid.getMessage());
            messages.addFlashAttribute("name", username);
            messages.addFlashAttribute("limit", limit);
            return "redirect:/admin/create";
        }
    }

    @GetMapping("/users/{username}")
    String manage(@PathVariable String username, Model model) {
        model.addAttribute("target", accounts.find(username));
        return "manage-user";
    }

    @PostMapping("/users/{username}/limit")
    String limit(@AuthenticationPrincipal Accounts.Identity actor, @PathVariable String username,
                 @RequestParam String limit, RedirectAttributes messages) {
        return update(() -> accounts.setLimit(actor, username, limit), "Storage limit saved.", messages);
    }

    @PostMapping("/users/{username}/status")
    String status(@AuthenticationPrincipal Accounts.Identity actor, @PathVariable String username,
                  @RequestParam boolean active, RedirectAttributes messages) {
        String notice = active ? "Account reactivated." : "Account deactivated. Files are still stored.";
        return update(() -> accounts.setActive(actor, username, active), notice, messages);
    }

    @PostMapping("/users/{username}/password")
    String reset(@AuthenticationPrincipal Accounts.Identity actor, @PathVariable String username,
                 @RequestParam String password, @RequestParam String confirmation,
                 @RequestParam(defaultValue = "") String currentPassword, RedirectAttributes messages) {
        return update(() -> accounts.resetPassword(actor, username, password, confirmation, currentPassword),
                "Password reset. Previous sessions have ended.", messages);
    }

    private String update(Runnable change, String notice, RedirectAttributes messages) {
        try {
            change.run();
            messages.addFlashAttribute("notice", notice);
        } catch (IllegalArgumentException invalid) {
            messages.addFlashAttribute("error", invalid.getMessage());
        }
        return "redirect:/admin/users/{username}";
    }
}
