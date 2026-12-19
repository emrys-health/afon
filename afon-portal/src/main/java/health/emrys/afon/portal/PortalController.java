package health.emrys.afon.portal;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Collection;
import java.util.List;

/**
 * What the portal shows.  It only reads: nothing here changes a project stack.  The one thing that it runs is the help of the cli, see {@link Help}.
 */
@RestController
@RequestMapping("/api")
class PortalController {

    private final PortalTheme theme;
    private final ProjectStacks projectStacks;
    private final Stacks stacks;
    private final Dirs dirs;
    private final Logs logs;
    private final Help help;

    PortalController(PortalTheme theme, ProjectStacks projectStacks, Stacks stacks, Dirs dirs, Logs logs, Help help) {
        this.stacks = stacks;
        this.help = help;
        this.dirs = dirs;
        this.logs = logs;
        this.theme = theme;
        this.projectStacks = projectStacks;
    }

    @GetMapping("/theme")
    PortalTheme theme() {
        return theme;
    }

    @GetMapping("/dirs/{name}")
    Dirs.Dir dir(@PathVariable("name") String name) {
        return dirs.find(name).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No dir " + name));
    }

    @GetMapping("/help/commands")
    Collection<String> helpCommands() {
        return Help.COMMANDS;
    }

    @GetMapping("/help")
    Help.Output help(@RequestParam(name = "command", defaultValue = "") String command) {
        return help.of(command);
    }

    @GetMapping("/stacks")
    List<Stacks.Summary> stacks() {
        return stacks.list();
    }

    @GetMapping("/envs")
    List<Stacks.Env> envs() {
        return stacks.envs();
    }

    @GetMapping("/stacks/{id}/log")
    Logs.Log stackLog(@PathVariable("id") String id) {
        return logs.ofStack(id);
    }

    @GetMapping("/project-stacks")
    List<ProjectStacks.Summary> projectStacks() {
        return projectStacks.list();
    }

    @GetMapping("/project-stacks/{id}")
    ProjectStacks.Detail projectStack(@PathVariable("id") String id) {
        return projectStacks.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No project stack " + id));
    }

    @GetMapping("/project-stacks/{id}/log")
    Logs.Log log(@PathVariable("id") String id) {
        return logs.of(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No project stack " + id));
    }

    @ExceptionHandler
    ProblemDetail invalid(IllegalArgumentException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }
}
