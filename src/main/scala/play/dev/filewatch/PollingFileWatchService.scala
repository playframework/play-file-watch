/*
 * Copyright (C) from 2022 The Play Framework Contributors <https://github.com/playframework>, 2011-2021 Lightbend Inc. <https://www.lightbend.com>
 */

package play.dev.filewatch

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

import better.files.{ File => ScalaFile }

import annotation.tailrec

/**
 * A polling Play watch service. Polls in the background.
 */
class PollingFileWatchService(val pollDelayMillis: Int) extends FileWatchService {

  private def listRecursively(file: File): Iterator[ScalaFile] = {
    val root  = file.toPath
    val paths = Set.newBuilder[ScalaFile]
    Files.walkFileTree(
      root,
      new SimpleFileVisitor[Path] {
        override def preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult =
          visitFile(dir, attrs)

        override def visitFile(path: Path, attrs: BasicFileAttributes): FileVisitResult = {
          if (path != root) paths += ScalaFile(path)
          FileVisitResult.CONTINUE
        }

        override def postVisitDirectory(dir: Path, error: IOException): FileVisitResult =
          if (error == null) FileVisitResult.CONTINUE else visitFileFailed(dir, error)

        override def visitFileFailed(path: Path, error: IOException): FileVisitResult = error match {
          // A file can disappear while we walk the directory.
          case _: NoSuchFileException => FileVisitResult.CONTINUE
          case _                      => super.visitFileFailed(path, error)
        }
      }
    )
    paths.result().iterator
  }

  def watch(filesToWatch: Seq[File], onChange: () => Unit) = {

    @volatile var stopped = false

    val thread = new Thread(
      new Runnable {
        def run() = {
          var state = WatchState.empty
          while (!stopped) {
            val (triggered, newState) = SourceModificationWatch
              .watch(() => filesToWatch.iterator.flatMap(listRecursively), pollDelayMillis, state)(stopped)
            if (triggered) onChange()
            state = newState
          }
        }
      },
      "play-watch-service"
    )
    thread.setDaemon(true)
    thread.start()

    new FileWatcher {
      def stop() = stopped = true
    }
  }
}

/**
 * Copied from sbt.
 */
object SourceModificationWatch {
  type PathFinder = () => Iterator[ScalaFile]

  @tailrec def watch(sourcesFinder: PathFinder, pollDelayMillis: Int, state: WatchState)(
      terminationCondition: => Boolean
  ): (Boolean, WatchState) = {
    import state._

    val paths            = Set.newBuilder[String]
    var lastModifiedTime = 0L
    sourcesFinder().foreach { file =>
      try {
        val modified = file.lastModifiedTime.toEpochMilli
        paths += file.toJava.getCanonicalPath
        lastModifiedTime = math.max(lastModifiedTime, modified)
      } catch {
        // An atomic save can move a temporary file away after the directory scan.
        case _: NoSuchFileException => ()
      }
    }
    val sourceFilesPath = paths.result()

    val sourcesModified =
      lastModifiedTime > lastCallbackCallTime ||
        previousFiles != sourceFilesPath

    val (triggered, newCallbackCallTime) =
      if (sourcesModified)
        (false, System.currentTimeMillis)
      else
        (awaitingQuietPeriod, lastCallbackCallTime)

    val newState =
      new WatchState(newCallbackCallTime, sourceFilesPath, sourcesModified, if (triggered) count + 1 else count)
    if (triggered)
      (true, newState)
    else {
      Thread.sleep(pollDelayMillis)
      if (terminationCondition)
        (false, newState)
      else
        watch(sourcesFinder, pollDelayMillis, newState)(terminationCondition)
    }
  }
}

final class WatchState(
    val lastCallbackCallTime: Long,
    val previousFiles: Set[String],
    val awaitingQuietPeriod: Boolean,
    val count: Int
) {
  def previousFileCount: Int = previousFiles.size
}

object WatchState {
  def empty = new WatchState(0L, Set.empty[String], false, 0)
}
