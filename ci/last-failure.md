# app-tests failure：run 48733592030 sha d7d3068c34695c61caf96c009a2c54f4601e00cd
```
AgentStatusTest > border shows during main screen calls and lingers only while the turn runs STARTED
TapTargetTest > ongoing notification resolves the running conversation at tap time STARTED
TapTargetTest > waiting for the user beats running and a subagent counts for its root STARTED
TapTargetTest > nothing running keeps the plain summon STARTED
TapTargetTest > capsule opens the conversation it speaks for, even just ended STARTED
TapTargetTest > ball tap while a task runs opens the running conversation STARTED
TapTargetTest > a run started in the quick panel reopens there STARTED
> Task :app:testDebugUnitTest FAILED
FAILURE: Build failed with an exception.
Caused by: org.gradle.api.internal.exceptions.MarkedVerificationException: There were failing tests. See the report at: file:///ho
```
ep.lambda$execute$2(ExecuteWorkBuildOperationFiringStep.java:67)
	at org.gradle.internal.execution.steps.ExecuteWorkBuildOperationFiringStep.execute(ExecuteWorkBuildOperationFiringStep.java:67)
	at org.gradle.internal.execution.steps.ExecuteWorkBuildOperationFiringStep.execute(ExecuteWorkBuildOperationFiringStep.java:39)
	at org.gradle.internal.execution.steps.IdentityCacheStep.execute(IdentityCacheStep.java:46)
	at org.gradle.internal.execution.steps.IdentityCacheStep.execute(IdentityCacheStep.java:34)
	at org.gradle.internal.execution.steps.IdentifyStep.execute(IdentifyStep.java:56)
	at org.gradle.internal.execution.steps.IdentifyStep.execute(IdentifyStep.java:38)
	at org.gradle.internal.execution.impl.DefaultExecutionEngine$1.execute(DefaultExecutionEngine.java:68)
	at org.gradle.api.internal.tasks.execution.DefaultTaskNodeExecutor.doExecute(DefaultTaskNodeExecutor.java:364)
	... 25 more


Deprecated Gradle features were used in this build, making it incompatible with Gradle 10.

You can use '--warning-mode all' to show the individual deprecation warnings and determine if they come from your own scripts or plugins.

For more on this, please refer to https://docs.gradle.org/9.8.2/userguide/command_line_interface.html#sec:command_line_warnings in the Gradle documentation.

BUILD FAILED in 1m 57s
43 actionable tasks: 24 executed, 19 from cache
Configuration cache entry stored.
