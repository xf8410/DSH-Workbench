# app-tests failure：run 46655389258 sha 38bee1bcd26b6cc9887a4630a80a673fb5c0bad9
```
> Task :app:testDebugUnitTest
```
o/github/jackwener/dsh/core/extensions/LocalizedDecodingTest.kt:33:50 Unnecessary non-null assertion (!!) on a non-null receiver of type 'LocalizedText'.
w: file:///home/runner/work/DSH-Workbench/DSH-Workbench/app/src/test/java/io/github/jackwener/dsh/core/extensions/LocalizedDecodingTest.kt:68:39 Unnecessary non-null assertion (!!) on a non-null receiver of type 'UserError'.
w: file:///home/runner/work/DSH-Workbench/DSH-Workbench/app/src/test/java/io/github/jackwener/dsh/core/platform/ShellFilesTest.kt:16:67 Only safe (?.) or non-null asserted (!!.) calls are allowed on a nullable receiver of type 'File?'.
w: file:///home/runner/work/DSH-Workbench/DSH-Workbench/app/src/test/java/io/github/jackwener/dsh/core/provider/ProvidersTest.kt:255:17 Redundant creation of Json format. Creating instances for each use can be slow.
w: file:///home/runner/work/DSH-Workbench/DSH-Workbench/app/src/test/java/io/github/jackwener/dsh/core/provider/ProvidersTest.kt:264:23 Redundant creation of Json format. Creating instances for each use can be slow.

> Task :app:compileDebugUnitTestJavaWithJavac NO-SOURCE
> Task :app:hiltCollectClassesDebugUnitTest
> Task :app:copyRoomSchemas
> Task :app:processDebugUnitTestJavaRes
> Task :app:hiltAggregateDepsDebugUnitTest FROM-CACHE
> Task :app:hiltJavaCompileDebugUnitTest NO-SOURCE
> Task :app:transformDebugUnitTestClassesWithAsm
> Task :app:testDebugUnitTest
