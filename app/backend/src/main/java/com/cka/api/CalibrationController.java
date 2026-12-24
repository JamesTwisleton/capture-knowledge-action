package com.cka.api;

import com.cka.core.Thresholds;
import com.cka.pipeline.CalibrationService;
import com.cka.pipeline.CalibrationSuggestion;
import com.cka.pipeline.MovePreview;
import com.cka.provider.decision.SqlThresholds.Line;
import java.security.Principal;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Where the lines sit, where people's decisions say they should, and the one way to move one. */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
class CalibrationController {

    private final CalibrationService calibration;

    @GetMapping("/suggestions")
    List<CalibrationSuggestion> suggestions() {
        return calibration.suggestions();
    }

    @GetMapping("/thresholds")
    Thresholds thresholds() {
        return calibration.lines();
    }

    /** What moving one line would have changed. Names the line as {@link #move} does. */
    @GetMapping("/thresholds/preview")
    MovePreview preview(
            @RequestParam(required = false) Double mention, @RequestParam(required = false) Double mentionFloor) {
        requireOne(mention, mentionFloor);
        return mention != null
                ? calibration.preview(Line.MENTION, mention)
                : calibration.preview(Line.MENTION_FLOOR, mentionFloor);
    }

    @PutMapping("/thresholds")
    Thresholds move(@RequestBody Move request, Principal person) {
        if (request.close() != null) {
            throw invalid("The close line cannot be moved: every close waits for a person, however high its score");
        }
        requireOne(request.mention(), request.mentionFloor());
        if (request.from() == null) {
            throw invalid("from must say where the line is now");
        }
        return request.mention() != null
                ? calibration.move(Line.MENTION, request.from(), request.mention(), person.getName())
                : calibration.move(Line.MENTION_FLOOR, request.from(), request.mentionFloor(), person.getName());
    }

    private static void requireOne(Double mention, Double mentionFloor) {
        if ((mention == null) == (mentionFloor == null)) {
            throw invalid("Name one line to move: mention or mentionFloor");
        }
    }

    private static ResponseStatusException invalid(String why) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, why);
    }

    /**
     * @param from  where the person saw the line, so that an old page cannot move it
     * @param close only to refuse it aloud: a request that seemed to work would be worse
     */
    record Move(Double mention, Double mentionFloor, Double from, Double close) {}
}
