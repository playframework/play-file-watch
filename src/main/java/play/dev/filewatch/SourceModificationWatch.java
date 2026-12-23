/*
 * Copyright (C) from 2022 The Play Framework Contributors <https://github.com/playframework>, 2011-2021 Lightbend Inc. <https://www.lightbend.com>
 */

package play.dev.filewatch;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.util.HashSet;
import java.util.function.Supplier;

public final class SourceModificationWatch {

  private SourceModificationWatch() {}

  public static class Result {
    private final boolean triggered;

    private final WatchState state;

    public boolean isTriggered() {
      return triggered;
    }

    public WatchState getState() {
      return state;
    }

    public Result(boolean triggered, WatchState state) {
      this.triggered = triggered;
      this.state = state;
    }
  }

  public static Result watch(
      final Supplier<Iterable<File>> sourcesFinder,
      final int pollDelayMillis,
      WatchState state,
      final Supplier<Boolean> terminationCondition) {
    while (true) {
      var sourceFilesPath = new HashSet<String>();
      long lastModifiedTime = 0L;
      for (var file : sourcesFinder.get()) {
        try {
          var modified = Files.getLastModifiedTime(file.toPath()).toMillis();
          sourceFilesPath.add(file.getCanonicalPath());
          lastModifiedTime = Math.max(lastModifiedTime, modified);
        } catch (NoSuchFileException ignored) {
          // An atomic save can move a temporary file away after the directory scan.
        } catch (IOException e) {
          throw new RuntimeException(e);
        }
      }

      var sourcesModified =
          lastModifiedTime > state.getLastCallbackCallTime()
              || !state.getPreviousFiles().equals(sourceFilesPath);

      var triggered = sourcesModified ? false : state.isAwaitingQuietPeriod();
      var newCallbackCallTime =
          sourcesModified ? System.currentTimeMillis() : state.getLastCallbackCallTime();

      var newState =
          new WatchState(
              newCallbackCallTime,
              sourceFilesPath,
              sourcesModified,
              triggered ? state.getCount() + 1 : state.getCount());
      if (triggered) {
        return new Result(true, newState);
      }
      try {
        Thread.sleep(pollDelayMillis);
      } catch (InterruptedException e) {
        throw new RuntimeException(e);
      }
      if (terminationCondition.get()) {
        return new Result(false, newState);
      }
      state = newState;
    }
  }
}
