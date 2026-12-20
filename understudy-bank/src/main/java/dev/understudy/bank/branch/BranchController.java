package dev.understudy.bank.branch;

import java.io.IOException;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Sends real applications, a batch at a time, so that each one can be followed in Operate. */
@RestController
class BranchController {

  private static final int LARGEST_BATCH = 50;

  private final Branch branch;

  BranchController(Branch branch) {
    this.branch = branch;
  }

  @PostMapping("/branch/batches")
  List<Branch.Result> send(@RequestParam(defaultValue = "5") int size) throws IOException, InterruptedException {
    if (size < 1 || size > LARGEST_BATCH) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "size must be 1 to " + LARGEST_BATCH);
    }
    return branch.send(size);
  }
}
