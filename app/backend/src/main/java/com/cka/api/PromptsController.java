package com.cka.api;

import com.cka.core.Prompt;
import com.cka.provider.prompt.PromptStore;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * The summary prompts, for the prompt editor. Every pipeline shares them.
 *
 * <p>There is no way to change or delete a version, only to add the next one: each summary records
 * the version that produced it, and that has to stay readable.
 */
@RestController
@RequestMapping("/api/prompts")
@CrossOrigin(origins = "${cka.api.allowed-origin}")
@RequiredArgsConstructor
class PromptsController {

    private final PromptStore prompts;

    @GetMapping
    List<Prompt> list() {
        return prompts.all();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Prompt save(@RequestBody NewPrompt request) {
        // Trimmed because a meeting's type always is, so " Stand-up" would never be used.
        return prompts.save(
                required("contentType", request.contentType()).strip(),
                required("instructions", request.instructions()));
    }

    private static String required(String field, String value) {
        if (value == null || value.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " must not be empty");
        }
        return value;
    }

    record NewPrompt(String contentType, String instructions) {}
}
