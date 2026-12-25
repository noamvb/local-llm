# Handoff

## 0.3.11 (25 Dec 2026)

Version 0.3.11 (22) brings the fixes from the review of all repositories (#74). #75 only names the
outside build steps by their exact version, and #76 raised the version.

The client copy changed, but only for dictation: `DictationClientV3` checks LocalLLM's signature
before it sends a recording, and a cancelled request reaches the service. Inbox is the only app that
uses it, and its next version has the new copy. Poop Schedule and Cannsheet don't use dictation, so
they need no update. The older Inbox keeps working, because the service contract is the same.

Checked:

- CI on `ee07663`, the released commit: **PASS**; unit tests, lint and the debug build.
- The [public APK](https://github.com/noamvb/local-llm/releases/tag/v0.3.11): checksum, package,
  version code 22, no debug build, and the same signer and permissions as 0.3.10.
- On a phone (Android 17), installed over 0.3.10 with `adb install -r`: same app ID and data folder,
  the installed file has the published checksum, the first screen shows the same as before, no crash.

Not tried: a request to the model, and dictation from Inbox with the new client copy.

## 0.3.10 (23 Dec 2026)

Version 0.3.10 (21) answers "What was my average time on the toilet?" with the duration, see below
(#70). #71 raised the version. The contract and the client copy are unchanged, so no other app needs
an update.

Checked:

- CI on `4c3d68a`, the released commit: **PASS**; unit tests, lint and the debug build.
- The [public APK](https://github.com/noamvb/local-llm/releases/tag/v0.3.10): checksum, package,
  version code 21, the same signer as 0.3.9, and the new code is in it.

- On the owner's phone, updated over 0.3.9 with adb: the installed file is the public one and the
  data was kept. In Poop Schedule 2.0.2, "my average time on the toilet", "how much time", the usual
  time of day, the time between visits and a comparison with last week each got an answer. The
  averages agree with the entries in the history. No crash.

Not checked: Cannsheet, a daily summary written by 0.3.10, and the switch for both apps on the phone.

## Average time (23 Dec 2026)

"What was my average time on the toilet?" was answered with the entries in the morning, afternoon,
evening and night. Every question with "time" was about the time of day. Now "my average time",
"time on the toilet" and "how much time" ask Poop Schedule for the average duration alone. "What
time do I usually go?" and "the average time I go" are still about the time of day. Questions that
only Cannsheet answers are unchanged, and so are the contract and the client copy. Released as
0.3.10 (21).

"The average time between visits" still gets the time of day next to the interval. With the interval
alone, the model often wrote "you have two entries", which no fact says, and the answer check
refused 9 of 12 answers about two entries.

Checked, on a Linux machine:

- `./gradlew testDebugUnitTest assembleDebug lintDebug`: **PASS**; 408 app and 45 client tests,
  0 lint errors. An init script outside the repository fetched Robolectric's files from a mirror.
- `bash scripts/localllm_v1_client.sh check-local` and `git diff --check`: **PASS**.
- Three of the four new tests fail on the old code. The fourth keeps the time between visits.
- 88 answers by the model on a computer, to five questions about five sets of made-up entries,
  counted by Poop Schedule 2.0.1. All numbers and units are right. The answer check refused 3 of
  them, all to "What was my average time on the toilet last week?" (40 answers): the model had added
  "This average was calculated based on the recorded data", which names no fact.

Tried on the owner's phone with 0.3.10, see above.

## 0.3.9 (23 Dec 2026)

Version 0.3.9 (20) names the unit of a length of time, see below (#66). #67 raised the version. The
contract and the client copy are unchanged, so no other app needs an update.

Checked:

- CI on `6ec8381`, the released commit: **PASS**; unit tests, lint and the debug build.
- The [public APK](https://github.com/noamvb/local-llm/releases/tag/v0.3.9): checksum, package,
  version code 20, the same signer as 0.3.8, and the new code is in it.

- On the owner's phone, updated over 0.3.7 with adb: the installed file is the public one and the
  data was kept. In Poop Schedule 2.0.2, questions about pain, all symptoms, duration, the time
  between entries and more pain than last week each got an answer. Lengths of time came with
  minutes and hours. The averages of pain, duration and time between entries agree with the
  entries in the history. Cannsheet 1.15.3 answered a question about yesterday. No crash.

Not checked: a daily summary written by 0.3.9, and the switch for both apps on the phone.

## Units of time (23 Dec 2026)

"How long did I take last week?" was answered with "an average duration of 5". Poop Schedule sends
"5" and "minutes" apart, and LocalLLM gave the model only the number. Now it gets "5 minutes", also
when it is reminded of an earlier answer. Saved facts and comparisons stay as they were, and the
contract and the client copy are unchanged. Released as 0.3.9 (20).

Checked, on a Linux machine:

- `./gradlew testDebugUnitTest assembleDebug lintDebug`: **PASS**; 404 app and 45 client tests,
  0 lint errors. An init script outside the repository fetched Robolectric's files from a mirror.
- `bash scripts/localllm_v1_client.sh check-local` and `git diff --check`: **PASS**.
- Two of the three new tests fail on the old code. The third makes sure that counts get no unit.
- 30 answers by the model on a computer, to two questions about five sets of made-up entries,
  counted by Poop Schedule 2.0.1. All name the right unit: seconds, minutes, hours or days.
- 44 comparison answers are the same as before.

Tried on the owner's phone with 0.3.9, see above.

Not fixed here:

- The answer check compares the number and not the unit, so "5 hours" would pass for 5 minutes. The
  model did not write that in any answer.
- "What was my average time on the toilet?" is taken for a question about the time of day. Fixed
  later, see "Average time" above.

## 0.3.8 (23 Dec 2026)

Version 0.3.8 (19) answers questions about symptoms, see below (#63). #64 raised the version. The
contract and the client copy are unchanged, so no other app needs an update.

Checked:

- CI on `b8c0239`, the released commit: **PASS**; unit tests, lint and the debug build.
- The [public APK](https://github.com/noamvb/local-llm/releases/tag/v0.3.8): checksum, package,
  version code 19, the same signer as 0.3.7, and the new code is in it.
- 16 more answers by the model on a computer, about pain and smoking together, with facts from both
  apps: the right numbers, and none names a cause.

0.3.8 itself was never on a phone. Its answers were tried there with 0.3.9, see above.

## Questions about symptoms (23 Dec 2026)

"Did I have pain last week?" was answered with the counts of blood and mucus, and "Was there mucus
last week?" with the number of entries. Now an answer is about the symptoms that the question names:
for pain and straining, the entries that have it and the average rating; for urgency the average
rating; for blood, mucus and incomplete evacuation the count. "Symptoms" in general are all six.
`docs/ASSISTANT_ARCHITECTURE.md` has the rules, `docs/DECISIONS.md` the reasons. The contract and
the client copy are unchanged. Released as 0.3.8 (19).

Four things to know:

- A symptom that was never recorded in the period has no answer, even if there are entries.
- The entries with pain or straining are a second query to Poop Schedule, with the filter
  `poop.symptom`. Poop Schedule has it since 1.4.0. If an app doesn't know the filter, only the
  average rating is given.
- "Did I strain?" was taken for a cannabis strain. "Was there any strain?" still is.
- Asked in Poop Schedule, a question about a symptom and smoking needs both apps.

Checked, on a Linux machine:

- `./gradlew testDebugUnitTest assembleDebug lintDebug`: **PASS**; 401 app and 45 client tests,
  0 lint errors. An init script outside the repository fetched Robolectric's files from a mirror.
- `bash scripts/localllm_v1_client.sh check-local` and `git diff --check`: **PASS**.
- The 14 new or changed tests fail on the old code, after the parts that need `Symptom` were taken
  out of them.
- The facts for 23 questions, from the counting code of Poop Schedule 2.0.1 and four sets of made-up
  entries, read one by one.
- 92 whole answers to 23 questions about one period, written by the model on a computer. 91 have
  the right numbers and passed the answer check, the longest with 70 words. One had no answer,
  because nobody had filled in mucus in those entries.
- Android runs `java.util.regex` on ICU, the unit tests do not. All 100 patterns find the same in
  ICU 74, in 903 texts.

Not checked: anything on a phone.

Not fixed here:

- Only the average rating is known, so "What was my worst pain?" and "When do I have pain?" get the
  entries and the average. "On how many days did I have pain?" gets the number of entries, not days.
- Cannsheet records no symptoms. Asked there, "Did I have pain last week?" is answered with the
  consumption entries.
- Health questions such as "Why do I have pain?" are not refused. They get the same numbers.

## 0.3.7 (23 Dec 2026)

Version 0.3.7 (18) compares two periods, see below (#58). #59 raised the version. The contract and
the client copy are unchanged, so no other app needs an update. Cannsheet 1.15.3 and Poop Schedule
2.0.1 are the first versions that show the days of both periods.

Checked:

- CI on `9be267d`, the released commit: **PASS**; unit tests, lint and the debug build.
- The [public APK](https://github.com/noamvb/local-llm/releases/tag/v0.3.7): checksum, package,
  version code 18, the same signer as 0.3.6, and the new code is in it.
- The code of both apps shows the right days for all 50 pairs of periods in
  `compared-periods.tsv`.
- On the owner's Fold (Android 17), updated in place from 0.3.3 together with Cannsheet 1.15.3 and
  Poop Schedule 2.0.1. The installed file is the public APK, and the data folder and the first
  install date stayed the same. Seven questions were asked in the two apps: three comparisons with
  last week, yesterday in each app, the stash, and one about smoking in Poop Schedule that was
  asked back. The counts match the calendars on the start screens of both apps. The rule answered
  within about 4 seconds, the model within 14. No app crashed.

Not checked: a daily summary written by 0.3.7, and a download of the model on the phone.

## Questions that compare two periods (23 Dec 2026)

"Did I smoke more than last week?" was answered for one of the two weeks. Now LocalLLM asks the
apps for both, and `PeriodComparison` words the answer without the model.
`docs/ASSISTANT_ARCHITECTURE.md` has the rules, `docs/DECISIONS.md` the reasons. The contract and
the client copy are unchanged. Released as 0.3.7 (18).

Four things to know:

- The saved period is `<period> vs <period>`. Cannsheet up to 1.15.2 and Poop Schedule up to 2.0.0
  don't know this text and leave out the line with the days.
- "Did I smoke more this week?" is now a comparison too, with last week. So is "Am I smoking less?",
  with the last 30 days and the 30 days before.
- Asked in Poop Schedule, a question about smoking or purchases needs "Also use Cannsheet". It was
  answered with the entries of Poop Schedule before.
- "Straining" was taken for a cannabis strain, and "potty" for pot. Neither is any more.

Checked, on a Linux machine:

- `./gradlew testDebugUnitTest assembleDebug lintDebug`: **PASS**; 388 app and 45 client tests,
  0 lint errors. An init script outside the repository fetched Robolectric's files from a mirror.
- `bash scripts/localllm_v1_client.sh check-local` and `git diff --check`: **PASS**.
- The new tests for the router and the orchestrator fail on the old code. The two test classes for
  comparisons need code that it does not have.
- 62 comparison answers from the counting code of both apps, with made-up entries, read one by one.
- Android runs `java.util.regex` on ICU, the unit tests do not. All 87 patterns find the same in
  ICU 74, in 1,038 texts from questions and answers.

Not checked: anything on a phone.

Not fixed here: the daily summaries still ask for `PREVIOUS_EQUAL_PERIOD` and get one period.

## 0.3.6 (22 Dec 2026)

Version 0.3.6 (17) answers for the days that a question names, see below (#53). #54 raised the
version. The contract and the client copy are unchanged, so no other app needs an update.

Checked:

- CI on `678e0f5`, the released commit: **PASS**; 366 app and 45 client tests, lint and the debug
  build.
- The [public APK](https://github.com/noamvb/local-llm/releases/tag/v0.3.6): checksum, package,
  version code 17, the same signer as 0.3.5, and the new code is in it.

Not checked: anything on a phone, including the update from 0.3.5.

## Questions about last week, November and other periods (22 Dec 2026)

The router knew only a few periods, such as today, yesterday and the last 30 days. "Last week",
"the last two weeks", "since Monday", "in November" and "last year" were all answered for the last
30 days. The new `PeriodParser` finds the days that a question names.
`docs/ASSISTANT_ARCHITECTURE.md` has its rules. The contract and the client copy are unchanged.
Released as 0.3.6 (17).

Four things to know:

- "This week" and "this month" have changed. They were the last 7 and 30 days, and now start on
  Monday and on the 1st. "The last week" and "the past month" still count back from today.
- A time without clear dates, such as "last spring", "before November" or "12/05/2026", is asked
  back, and "next month" is refused as a look ahead. Both got the last 30 days before.
- The prompt leaves out a period given as dates, also for yesterday, where it said "the previous
  day". Neither app sends the dates as facts, so an answer that repeats them is refused. History
  stores the dates, and Poop Schedule shows them.
- The answer check counts 12 months as 365 days, as the router does. It refuses "the last 30 days"
  if the facts cover dates, such as the 30 days of November.

Checked, on a Linux machine:

- `./gradlew testDebugUnitTest assembleDebug lintDebug`: **PASS**; 366 app and 45 client tests,
  0 lint errors. An init script outside the repository fetched Robolectric's files from a mirror.
- `bash scripts/localllm_v1_client.sh check-local` and `git diff --check`: **PASS**.
- The new tests fail on the old code, except the one about questions without a period. It guards
  against finding a period where there is none.
- 383 questions, asked on several days: all get the expected days.
- Android runs `java.util.regex` on ICU, the unit tests do not. All patterns of the router and the
  answer check find the same in ICU 74, in 529 texts from questions and 439 answers.
- The pinned CPU model with made-up facts of both apps, judged by the answer check: 66 of 69
  answers about dates pass without a period in the prompt, 64 with the words of the question and
  48 with the dates. For yesterday it is 110 of 111, and 109 with "the previous day". For the
  last 1 to 730 days it is 49 of 54.
- None of about 1,400 recorded answers for both apps that passed before is refused now.

Not checked: anything on a phone.

Found on the way, not fixed here:

- Cannsheet's Assistant did not show which days an answer covers, and said "Output Failed
  Verification" when the Assistant asked back or refused. Cannsheet 1.15.2 (22 Dec 2026) fixes both.
  Like Poop Schedule, it reads the days from the text of the saved period, such as
  `LastDays(days=30)`. If these classes or fields are renamed, the line vanishes in both apps.
- A question that compared two periods was answered for the first one only. Fixed on 23 December,
  see above.

## Merged branches (22 Dec 2026)

`delete-merged-branches.yml` is started by hand on `main`. It lists the branches whose pull request
went into `main` and that have not changed since. Started with `delete`, it also deletes them.
"Restore branch" on a pull request brings its branch back. Cannsheet and Poop Schedule have the same
job.

## 0.3.5 (22 Dec 2026)

Version 0.3.5 (16) holds the three changes described below: model downloads (#49), the answer
check (#48) and questions about the stash (#47). #50 raised the version. The contract and the
client copy are unchanged, so no other app needs an update.

Checked:

- CI on `2236047`, the released commit: **PASS** on the second attempt; 352 app and 45 client
  tests, lint and the debug build.
- The [public APK](https://github.com/noamvb/local-llm/releases/tag/v0.3.5): checksum, package,
  version code 16, the same signer as 0.3.4, and the new code and links are in it.

Not checked: anything on a phone, including the update from 0.3.4.

The first runs for #50 and for `2236047` failed, because Maven Central refused Robolectric's
download with HTTP 429, as it did for 0.3.4. Since #51 the workflows keep that file once a run has
downloaded it. GitHub deletes a cache that nothing has used for seven days, so the first run on
`main` after a longer pause can fail the same way.

## Model downloads work again (22 Dec 2026)

On a phone without a model, every Gemma download failed: Google has replaced three of the four
files in `ModelCatalog.kt` and removed the Snapdragon NPU one, and the links pointed at `main`,
the newest version. Each link now names the revision that still has the exact file, so the
pinned size and SHA-256 are unchanged. The speech models were not affected, but their links had
the same weakness and are pinned too. An installed model is not touched. Released
as 0.3.5 (16).

To move to a newer file, change the revision, the size and the digest together. The newer E2B
CPU file was tried on 22 December: its answers were not better, and it does not start on
LiteRT-LM 0.16.1.

Checked, on a Linux machine:

- `./gradlew testDebugUnitTest assembleDebug lintDebug`: **PASS**; 352 app and 45 client tests,
  0 lint errors. An init script outside the repository fetched Robolectric's files from a mirror.
- `bash scripts/localllm_v1_client.sh check-local` and `git diff --check`: **PASS**.
- The new test fails on the old code.
- HuggingFace reports the pinned size and SHA-256 for all six links. With the old links, three
  Gemma files differed and one gave HTTP 404.
- The default model (`gemma-4-E2B-it-gpu`, 2.01 GB), downloaded in full through its new link, has
  the pinned SHA-256.

Not checked: a download inside the app on a phone.

## The answer check reads number words (22 Dec 2026)

The answer check knew numbers only as digits, but the model writes most small numbers as words.
So "You recorded one entry" was refused, and "You had three entries in the Morning" passed when
the fact said 1. It now reads words as numbers, with these rules:

- A count must stand in a fact's value, denominator or qualifier. The qualifier is new. The
  prompt shows it, so the model quotes it: "recorded for 3 of 4 entries".
- A number in a fact's label supports only that name: "Type 4", but not "4 entries" or "Type 3".
- 1, 2, 7, 30 and 90 no longer pass everywhere. A length of time passes if the facts cover it:
  "the last thirty days", "three months" for 90 days, "24 hours" for today. After "last", "past"
  or "previous" any other length is refused, even if a fact happens to have that number.
- `coveragePercent` supports nothing. It is 100 on most facts, so "100 entries" always passed.

`validate` takes the covered period as a new, optional argument. The contract and the client copy
are unchanged. Released as 0.3.5 (16).

Checked, on a Linux machine:

- `./gradlew testDebugUnitTest assembleDebug lintDebug`: **PASS**; 351 app and 45 client tests,
  0 lint errors. An init script outside the repository fetched Robolectric's files from a mirror.
- `bash scripts/localllm_v1_client.sh check-local` and `git diff --check`: **PASS**.
- The eight new tests fail on the old code.
- Answers of the pinned CPU model to made-up facts in Poop Schedule's wording: 82 of 84 about
  yesterday pass (was 59), and 144 of 156 about other periods (was 99). The 68 newly accepted
  answers were read against their facts, and all are right.
- None of about 1,150 recorded answers for both apps that passed before is refused now.
- The same answers with one number made wrong: 17% of the wrong number words still pass (was
  72%) and 16% of the wrong digits (was 44%), mostly because another fact has that number.

Not checked: anything on a phone.

Found on the way, not fixed here:

- The router knows only a few periods. "Last week", "the last two weeks", "since Monday", "in
  November" and "last year" are all answered for the last 30 days, and the answer seldom says so.
  Fixed in 0.3.6, see above.
- Still refused: a sentence that names no fact, such as "This average is rising", and "This
  results in a total of 12", because "results in" counts as causal language.
- The prompt gives no unit, so an average of 7 minutes becomes "an average duration of 7". Fixed on
  23 Dec, see "Units of time".

## Questions about the stash (22 Dec 2026)

"What do I have left in my stash?" was refused almost every time. The router gives a question
without a time the last 30 days, the model then adds "This information pertains to the last 30
days", and no fact supports that sentence. But Cannsheet counts the stash as it is now, so a
question that asks only for the stash has no period any more, in the prompt or in history.
That holds for every time it names: "What did I have left in my stash yesterday?" was answered
with today's stash as if it were yesterday's. A question that also asks for something else
keeps its period. The contract and the client copy are unchanged. Released as
0.3.5 (16).

Checked, on a Linux machine:

- `./gradlew testDebugUnitTest assembleDebug lintDebug`: **PASS**; 343 app and 45 client tests,
  0 lint errors. An init script outside the repository fetched Robolectric's files from a mirror.
- `bash scripts/localllm_v1_client.sh check-local` and `git diff --check`: **PASS**.
- The new test fails on the old code.
- The pinned CPU model and the real answer check, with eleven questions about the stash alone and
  five made-up stashes: 55 of 55 answers accepted. With the old prompt it was 9 of 55, and 5 of
  those 9 gave today's stash as yesterday's. On the first eleven answers, "now" as the period
  passed 9 times and "today" 2 times, against 11 without a period.
- Questions that ask for the stash and something else, unchanged: 40 of 40 accepted.

Not checked: anything on a phone.

Found on the way, not fixed here:

- The router knows a stash question only by the words "stash", "inventory" and "remaining". "What
  do I have left?" and "How many carts do I have left?" are answered with the number of uses.
- Cannsheet writes "12 (1 unopened)". With exactly one unopened product, 3 of 11 answers called it
  one of the open ones.

## Questions about yesterday, "every", and 0.3.4 (22 Dec 2026)

"Yesterday" and "today" both became `LastDays(1)`, which always runs up to today, so a
question about yesterday was answered for today. "every", "never" and "however" were
answered for all time, because the router looked for the letters "ever". Yesterday is now
sent as `ExplicitDates` with the date before today in the phone's time zone, and the words
are matched whole. The contract and the client copy are unchanged, so no other app needs an
update. #42 holds the change and #44 raised the version to 0.3.4 (15).

The prompt calls this period "the previous day" and gives no date (since 0.3.6 it names no period,
see above). The model repeats a date, and the answer check then rejects the answer, because no fact
carries that date. History stores the date, and Poop Schedule shows it.

A bound service can be frozen while its client is in the background. `InferenceService.kt`,
the manifest, `docs/ARCHITECTURE.md` and `docs/DECISIONS.md` said it could not, and are
corrected.

Checked, on a Linux machine and in CI:

- `./gradlew --no-daemon testDebugUnitTest assembleDebug`: **PASS**; 342 app and 45 client
  tests. An init script outside the repository fetched Robolectric's files from a mirror.
- `./gradlew --no-daemon lintDebug`: **PASS**; 0 errors, and no new warning from this change.
- `bash scripts/localllm_v1_client.sh check-local` and `git diff --check`: **PASS**.
- The nine new tests all fail on the old code.
- Poop Schedule's own `PoopFactsCalculator`, given the new query, counts yesterday only, also
  one minute after midnight and on days of 23 and 25 hours.
- The wording, with the pinned CPU model and the real answer check, on 84 answers each: "the
  previous day" passed 59 times, the old `LastDays(days=1)` 56, "yesterday" 43, the date 42.
- CI on `71bbb50`, the released commit: **PASS** on the second attempt. In the first, Maven
  Central refused Robolectric's download (HTTP 429), so `AssistantHistoryDatabaseTest` could
  not start; the other 339 tests passed.
- The [public APK](https://github.com/noamvb/local-llm/releases/tag/v0.3.4): checksum,
  package, version code 15, the same signer as 0.3.3, and the new code is in it.

Not checked: anything on a phone, including the update from 0.3.3.

Found on the way, not fixed here:

- Cannsheet up to 1.15.0 ignores the period. Every answer gives the numbers of the range its
  Insights screen loaded last, 180 days at first. Cannsheet 1.15.1 answers for the days asked
  about.
- The answer check does not know number words, and refuses a number that stands only in a fact's
  label or qualifier ("Bristol Type 4"). Fixed in 0.3.5, see above. Telling the model to write
  digits did not help.
- On Hugging Face, three of the four files in `ModelCatalog.kt` have been replaced and the
  Snapdragon NPU file is gone, so downloading a model again would fail. Fixed in 0.3.5, see
  above.
- Every CI run downloads Robolectric's Android file from Maven Central again, so the HTTP 429
  can come back. It did, see 0.3.5. Since #51 `android-pr-checks.yml` keeps
  `~/.m2/repository/org/robolectric` between runs, and `release-apk.yml` reads it.

## Conversations by app, and 0.3.3 (22 Dec 2026)

0.3.2 kept only the newest turn of a conversation, and one thread ID meant one
conversation for all apps. Cannsheet and Poop Schedule used the same ID for their daily
summaries, so each deleted the other's. Fixed in #39 with a database migration; the
reasons are in `docs/DECISIONS.md`. #40 raised the version to 0.3.3 (14). The release
also contains the Compose update from #38.

Checked:

- All unit tests and lint, locally and in CI on `216cca5`.
- The migration, with a database written by the real 0.3.2 code. All 66 pages of
  conversations read the same before and after, and the integrity check passed.
- The [public APK](https://github.com/noamvb/local-llm/releases/tag/v0.3.3): checksum,
  package, version code 14 and the same signer as 0.3.2.
- Installed over 0.3.2 on the owner's phone with adb. The installed file is the public one,
  app ID, data directory and first-install time are unchanged, and there was no crash.

Not checked: an answer written by the model on the phone with 0.3.3.

## Answer checker and queued assistant expiry (22 Oct 2026)

Based on `origin/main` `369f65d` (0.3.1). The answer checker now cites numberless
sentences using whole-word label/metric keywords with simple plural normalization,
splits paragraphs with a regex, extracts every number from legacy display values,
and accepts HALF_UP rounding to fewer decimal places. ISO fact-period date components
are grounded only in sentences that already cite a fact. Invented numbers,
currency/percentage mismatches, and clinical/causal language remain rejected.

The v2 assistant binder also handles queue expiry before execution: it delivers a
terminal TIMEOUT result, records TIMEOUT history under the authenticated client,
and cleans up the request without querying providers or running inference.

Added 19 validator tests covering T1-T8 and keyword/plural, precision, legacy-token,
date, and unit edge cases, plus two binder expiry tests. Existing test bodies are
unchanged. The focused regression run reproduced 13 new failures before implementation;
a later size/plural regression also failed before its fix.

Verification commands and outcomes:

- `./gradlew --no-daemon testDebugUnitTest assembleDebug`: **PASS**, 2m 58s;
  328 app and 45 client tests, zero failures/errors/skips; debug APK assembled.
- `./gradlew --no-daemon lintDebug`: **PASS**, 1m 53s; zero errors,
  15 app warnings, no client issues.
- `./gradlew --no-daemon :app:testDebugUnitTest --tests 'com.noamv.localllm.validation.SentenceCitationValidatorTest' --tests 'com.noamv.localllm.service.AssistantServiceV2BinderTest'`:
  initial red 33 tests/13 new failures; next run 35 tests/one new size/plural failure;
  all 35 pass in the final full suite. The first unqualified `testDebugUnitTest`
  attempt failed because its app-only filters also applied to the client module.
- `git diff --check`: **PASS**.

Validation is limited to JVM tests, compilation, assembly, and lint; no physical-device
inference has been exercised. Contracts, query-period semantics, release versions,
and signing are unchanged.

## Earlier branch context (16 Sep 2026)

Historical note: LocalLLM 0.2.3 was the released host on 2026-09-16. The sections below record
unreleased feature branch context; historical release and device evidence remains in Git
history.

## inbox-v3 branch (16 Sep 2026)

- **Purpose**: v3 dictation contract (transcribe via whisper.cpp, structure via
  Gemma with constrained JSON) for the Inbox client; first native code in the
  app; whisper.cpp vendored under third_party at da54572 (GPU backends,
  examples, tests stripped); a `sandbox` build type (applicationId suffix
  .sandbox, debug key, ${applicationId}-scoped INFERENCE permission) that
  installs beside the release app; Inbox's DEBUG signer approved for
  development only.
- **Measured on a Galaxy Z Fold 7**: whisper base.en 1.27 s for 3 s of audio after
  capping threads to the process's CPU affinity (was 12 s); Gemma structure()
  ~15 s cold, warm ~1-2 s; five sentences sorted correctly with the tolerant
  parser; constrained decoding needed ExperimentalFlags.enableConversationConstrainedDecoding.
- **Unit suite at HEAD**: `./gradlew --no-configuration-cache :app:testDebugUnitTest`
  executed at `c28ae02` passes 294 tests across 40 suites with zero failures, zero
  errors, and zero skips (quoted from `app/build/test-results/testDebugUnitTest`).
- **Open items**: whisper models cannot yet be downloaded from the manager screen
  (a DownloadableModel refactor of ModelStore was judged too wide for a
  delegated run; decision pending); release signing and merge to main not
  done; native libraries link dynamically (libwhisper, libggml*) rather than
  into one .so; libparakeet.so is built and unused; timings probes remain as
  Log.d.

## Current branch and scope

`codex/localllm-foreground-transfer` began from exact remote `main`
`c1e7721d0054d899c1f5bdbc450a4d42912ec96e` in the isolated worktree
`/private/tmp/localllm-foreground-transfer.Zzlr6a`.

This branch is the coherent Stage 1 user-started foreground model-transfer change. It has
not been pushed, opened as a pull request, merged, versioned, tagged, released, installed,
launched on a device, connected through ADB, or used for a real model download. No
production app, data, endpoint, signing configuration, or external repository was changed.
The original implementation is preserved in local commit
`adafbc69a1157de6453c5fad0c56effc18e18976`; the subsequent audit corrections are kept as
a separate follow-up commit rather than amending that evidence.

The repository has no `docs/PROJECT_STATE.md`. Current state is therefore recorded in the
repository's existing canonical README, architecture, API contract, decisions, and this
handoff.

## Implemented behavior

### Explicit foreground ownership

- Only a visible owner action in LocalLLM's manager calls
  `ModelTransferService.start(...)`. Binder status, authorized prewarm, generation,
  manager self-test, simple binding, boot, service restart, null-intent recreation, and
  process recreation have no acquisition entry point.
- The private non-exported service declares `foregroundServiceType="dataSync"` plus the
  base and data-sync foreground-service permissions. It calls `startForeground(...)`
  before model-directory, engine/status, network, or transfer work.
- The service owns the actual acquisition coroutine and cancellation boundary. Closing or
  recreating the manager screen does not cancel it. Repeated explicit starts coalesce onto
  the active session and cannot widen its one-run network policy.
- `START_NOT_STICKY`, rejection of null/unknown/retry commands, and a five-hour internal
  deadline prevent process death or platform retry from silently restarting a transfer.
- Both Android data-sync timeout callbacks request arbiter-aware cancellation immediately.
  A fixed two-second watchdog then forces the exact still-active session out of foreground
  and started state if ModelStore has not settled first. Cleanup uses the true latest ID
  recorded from every delivered start command and `stopSelfResult`.
- Foreground lifetime ends after SHA-256 verification and atomic promotion. Model
  initialization/inference is deliberately outside the `dataSync` lifetime.
- Session IDs are monotonic across service-object recreation within the app process. They
  fence progress, terminal state, cleanup, and late events, so an old settling callback
  cannot collide with a recreated service's first run.

### Whole-transfer network-cost boundary

- Default admission requires the exact active Android `Network` to have `VALIDATED`,
  `INTERNET`, `NOT_METERED`, and Wi-Fi transport.
- The owner may confirm a one-transfer mobile/metered override. It relaxes only Wi-Fi and
  unmetered requirements, never validation or internet capability, and it is not persisted.
- Policy mismatch returns immediately as typed manager state. The service never waits
  indefinitely for a hidden network constraint.
- OkHttp is pinned to the admitted Android `Network` through its socket factory and DNS,
  with transparent `retryOnConnectionFailure` disabled.
- Every bounded HTTP operation revalidates the same lease. More importantly, the
  lease-bound `Call.Factory` makes call creation atomic with the one-way policy fence and
  registers every call under that fence. Invalidation synchronously cancels every call
  registered by the run. If invalidation wins, the delegate factory is never reached; if
  creation wins, invalidation observes and cancels the call before returning.
- Network callbacks close the fence on their callback thread but marshal component/status
  work to the service's main-confined scope. Admission is rechecked only after callback
  registration ownership is stored, closing the inspection-to-registration race.
- Registration, admission, pinned-factory, model/status, and other post-foreground setup
  exceptions route through one typed terminal-failure and exact session cleanup boundary;
  they cannot escape `onStartCommand` or strand an active manager state.
- A per-request policy exception wrapped by `ModelAcquisitionException` is recovered from
  a bounded cause chain and remains the exact `POLICY_BLOCKED` reason. A later monitor
  callback is idempotent and cannot replace it with generic `FAILED`.

### Resume, verification, and artifact safety

- `ModelStore` keeps its original source-compatible public
  `ensureAvailable(build, onProgress)` entry point and adds an internal transport-aware
  entry point for the foreground owner.
- A valid complete `.part` file takes a local-only verification/promotion path. The service
  neither requires nor acquires a network lease, and its no-network call factory fails if
  an HTTP call is unexpectedly attempted.
- Missing bytes use existing strict resume semantics: remaining-space calculation,
  validated ranges, bounded 206 response loops, HTTP 416 recovery, maximum-size checks,
  SHA-256 verification, and atomic promotion.
- Cancellation immediately reaches both the service-owned job and registered OkHttp calls.
  For a started run, ordinary owner/policy/trim cancellation retains foreground/session
  ownership until ModelStore releases its files and publishes exact terminal disk state.
  Safely written partial bytes remain available for a later explicit owner action.
- A known-good installed artifact is never deleted before a replacement verifies and
  atomically promotes. Current single-writer acquisition still refuses to replace an
  installed compatible fallback merely because it is not the preferred build.
- Transfer stages now distinguish downloading, verifying, and installing. Exact byte state
  includes expected size, retained partial at start, current available bytes, remaining
  bytes, and cumulative response-body bytes transferred during this run.
- Cumulative transfer accounting counts every successfully read HTTP response-body byte,
  separately from retained-file growth. It includes same-percent reads, bytes later rejected
  and rolled back, and full re-downloads after HTTP 416 or ignored `Range`.
- Cancellation and verified promotion share one commit arbiter. Cancellation that claims
  first prevents the atomic move. Promotion that claims first finishes as committed or
  failed without being relabelled cancelled; target existence/length validation is inside
  the same commit. Exact terminal snapshots report installed/partial bytes after rollback,
  checksum deletion, promotion success, or promotion failure.

### Manager and notification behavior

- The manager exposes default unmetered-Wi-Fi download, an explicit one-run metered/mobile
  confirmation, active cancellation, typed terminal policy/failure details, transfer
  stages/bytes, and a separate installed-only Load action.
- An installed compatible but unloaded fallback remains truthful: download controls are
  disabled, transfer-byte diagnostics are not fabricated while idle, and the owner can
  load the installed artifact without crossing the acquisition boundary.
- The old manager self-test remains generation-only and cannot download.
- Foreground-start denial is surfaced to the owner instead of being swallowed.
- Notification content is deterministic and neutral: checked-in role/model labels,
  known byte evidence, verification/install stage, and an immutable explicit cancel
  `PendingIntent`. It contains no generated prose or personal facts.
- The unknown-size preflight notification says `Starting transfer`, is indeterminate, and
  omits zero-valued expected/remaining claims. `POST_NOTIFICATIONS` is not an admission
  gate; the open manager retains its cancel control when notification permission is denied.

### Installed-only Binder/prewarm boundary

- `LlmEngine.prepare()` and generation remain installed-artifact-only. The foreground
  service alone holds the `ModelAcquirer` transport boundary.
- `prewarmModel()` does only ticket capture and synchronous registration on the authorized
  Binder path. Reading lazy engine/status and inspecting model storage happens inside the
  application-scope coordinator coroutine, never on the Binder caller thread.
- Critical trim invalidates the process-work epoch first, synchronously cancels the
  foreground transfer second, cancels installed-only prewarm third, then coordinates
  native unload only if the engine already exists.
- The production-critical `EpochProcessJobCoordinator` retains repeat coalescing,
  cancellation propagation, stale-pre-trim rejection, and fresh-post-trim behavior tests.

### Contract and release boundary

- No AIDL, canonical client source, copied JSON contract, v1 transaction, v1 error value,
  signer allowlist, permission identity, or consumer copy changed.
- Canonical v1 digest remains
  `fafc994962f895399bdf2e2702255a31388236726847660e41f1a161aaa38f4b`.
- No `versionCode`, `versionName`, application ID, package/namespace, signing, endpoint,
  tag, release, CI publication, or model artifact changed.

## Review findings incorporated

The implementation was repeatedly reviewed at the security/lifecycle boundary while it
was being built. The final source includes corrections for all of these findings:

- network admission and monitoring now precede the first missing-byte acquisition job;
- one startup connectivity check was replaced by exact-network pinning, per-request
  validation, and atomic call creation/cancellation;
- complete partials retain their existing no-request offline promotion path;
- network callbacks no longer mutate main-confined service fields directly;
- preflight no longer falsely names the GPU build or reports a zero-byte transfer;
- installed-but-unloaded models retain a separate acquisition-free Load action;
- setup failures cannot escape or strand `STARTING` state;
- policy loss detected by the request validator or lease fence wins over a delayed callback;
- typed failure classification follows bounded wrapper cause chains;
- byte accounting counts every response-body read and terminal bytes are refreshed from
  actual installed/partial storage after cancellation, rollback, checksum deletion, and
  promotion outcomes;
- every delivered service start ID participates in exact `stopSelfResult` cleanup;
- ordinary cancellation waits for a started ModelStore operation to settle, while lazy
  pre-start rejection cleans immediately and platform timeout has a bounded watchdog;
- promotion and cancellation have one commit winner, and the installed-target postcondition
  is inside that arbitration boundary;
- session IDs cannot collide across service recreation in one process;
- prewarm engine/status disk work remains off the Binder caller thread;
- the full four-way epoch/coalescing test evidence was retained after removing the old
  application-owned acquisition wrapper; and
- documentation now matches exact critical-trim ordering and the direct-FGS versus
  user-initiated data-transfer tradeoff.

## Validation performed

All commands used JDK 17, the Android command-line SDK, the isolated Gradle home
`/private/tmp/gradle-localllm-foreground-transfer`, and in-process Kotlin compilation.

### Final focused gate

```bash
JAVA_HOME=/opt/homebrew/opt/openjdk@17 \
ANDROID_HOME=/opt/homebrew/share/android-commandlinetools \
GRADLE_USER_HOME=/private/tmp/gradle-localllm-foreground-transfer \
./gradlew --no-daemon --rerun-tasks :app:testDebugUnitTest \
  --tests 'com.noamv.localllm.transfer.*' \
  --tests 'com.noamv.localllm.service.ModelTransferManifestTest' \
  --tests 'com.noamv.localllm.service.TransferCallFenceTest' \
  --tests 'com.noamv.localllm.ModelStoreTest' \
  --tests 'com.noamv.localllm.engine.ProcessWorkEpochTest' \
  --tests 'com.noamv.localllm.ui.ManagerViewModelSchedulerTest' \
  -Pkotlin.compiler.execution.strategy=in-process
```

Result: `BUILD SUCCESSFUL` in 1 minute 33 seconds; all 27 Gradle tasks executed.
XML evidence reports 89 tests across seven suites, with zero failures, zero errors, and
zero skips:

- `ModelStoreTest`: 44;
- `ManagerViewModelSchedulerTest`: 8;
- `ProcessWorkEpochTest`: 4;
- `ModelTransferManifestTest`: 3;
- `ModelTransferSessionOwnerTest`: 10;
- `TransferCallFenceTest`: 3; and
- `ModelTransferTypesTest`: 17.

### Final full clean gate

```bash
JAVA_HOME=/opt/homebrew/opt/openjdk@17 \
ANDROID_HOME=/opt/homebrew/share/android-commandlinetools \
GRADLE_USER_HOME=/private/tmp/gradle-localllm-foreground-transfer \
./gradlew --no-daemon --rerun-tasks clean testDebugUnitTest assembleDebug lintDebug \
  -Pkotlin.compiler.execution.strategy=in-process
```

Result: `BUILD SUCCESSFUL` in 10 minutes 31 seconds; 100 actionable tasks, 99 executed and
one up-to-date. XML evidence reports 221 JVM tests total, all passing with zero failures,
errors, or skips:

- host app: 176 tests across 24 suites; and
- canonical client: 45 tests across nine suites.

The host debug APK and canonical client debug AAR assembled. App lint reports 24 warnings
and no errors; canonical client lint reports no issues. Packaging warned that
`libandroidx.graphics.path.so`, `libdatastore_shared_counter.so`, and `liblitertlm_jni.so`
could not be stripped and were packaged as-is.

### Contract and hygiene checks

```bash
bash scripts/localllm_v1_client.sh check-local
bash scripts/localllm_v1_client.sh manifest
git diff --check
git diff --name-only -- \
  client \
  app/src/main/aidl \
  app/src/main/java/com/noamv/localllm/contract
```

Results:

- canonical client, app AIDL, and app contract are synchronized;
- both digest commands report
  `fafc994962f895399bdf2e2702255a31388236726847660e41f1a161aaa38f4b`;
- the canonical/client/AIDL/contract diff is empty; and
- `git diff --check` reports no whitespace errors.

### Transient failures corrected before the final gates

- The first compile attempt found incorrect OkHttp `Dns` construction and Kotlin
  visibility exposure. The pinned factory now uses an object implementation and host-only
  types have compatible internal visibility; the next compile passed.
- An early focused attempt exposed ModelStore source compatibility after adding transport
  parameters. The original public signature was restored and the internal overload was
  added separately.
- A later focused run reported three failures: one stale `DownloadProgress` fixture, one
  brittle source assertion, and one notification test that omitted the explicit cumulative
  byte value. The fixture was updated, service control flow was made an exhaustive explicit
  local/network branch, and the presentation test now supplies the production byte
  evidence. The forced 73-test rerun and full 221-test gate then passed.

## Evidence boundary: not validated

The evidence above is source inspection, pure/JVM tests, Android manifest/static tests,
compilation, debug assembly, and lint only. It does **not** prove Android runtime behavior.

Not run or observed:

- Android instrumentation, emulator, or physical-device execution;
- actual foreground-service start timing, Android 15/target-36 timeout delivery, whether
  the two-second watchdog remains inside the platform grace, or late disk reconciliation
  after forced timeout cleanup;
- runtime behavior with `POST_NOTIFICATIONS` denied;
- real connectivity callback timing, Wi-Fi/cellular/VPN transitions, or data charging;
- a real HTTP model transfer, multi-gigabyte resume, checksum, or atomic promotion;
- real process death, system kill, critical trim, thermal pressure, or storage exhaustion;
- physical cancel/resume, screen-close continuation, or notification action behavior;
- LiteRT model initialization, inference, fallback loading, or native memory behavior;
- ADB, package installation, production-package readback, or production data access; and
- screenshots or recordings of the visible manager changes.

No platform-runtime claim should be inferred from the passing JVM/static suite. A later
sandbox/device task must announce its exact bounded plan and receive separate authorization
before ADB, installation, or a real model transfer.

## Deliberate non-goals still outstanding

This branch does not implement installed-model deletion, partial deletion, repair,
unload/reload, signed model manifests, automatic update downloads, multi-role v2 storage,
benchmarks, assistant protocols/history/providers, version changes, tags, releases, device
actions, or a real model download. It does not publish or copy a new v1 client because that
contract is unchanged.

## Relevant files

- `app/src/main/AndroidManifest.xml`
- `app/src/main/java/com/noamv/localllm/service/ModelTransferService.kt`
- `app/src/main/java/com/noamv/localllm/service/TransferNetworkMonitor.kt`
- `app/src/main/java/com/noamv/localllm/transfer/ModelTransferTypes.kt`
- `app/src/main/java/com/noamv/localllm/transfer/ModelTransferSessionOwner.kt`
- `app/src/main/java/com/noamv/localllm/transfer/ForegroundTransferCancellationRegistry.kt`
- `app/src/main/java/com/noamv/localllm/transfer/TransferNotificationPresentation.kt`
- `app/src/main/java/com/noamv/localllm/LocalLlmApplication.kt`
- `app/src/main/java/com/noamv/localllm/engine/ModelAcquirer.kt`
- `app/src/main/java/com/noamv/localllm/engine/LiteRtEngine.kt`
- `app/src/main/java/com/noamv/localllm/model/ModelStore.kt`
- `app/src/main/java/com/noamv/localllm/ui/ManagerViewModel.kt`
- `app/src/main/java/com/noamv/localllm/ui/MainActivity.kt`
- focused tests beside those boundaries and
  `app/src/test/java/com/noamv/localllm/ModelStoreTest.kt`
- `README.md`, `docs/ARCHITECTURE.md`, `docs/API_CONTRACT.md`,
  `docs/DECISIONS.md`, and this file.

## Recommended next action

Review the single local feature commit and its complete diff, then open one coherent pull
request against current `main`. CI should repeat the repository's required gates. Visible
manager changes should receive screenshots or a short recording in a later authorized
emulator/device validation step. Merging or releasing this branch would not authorize
installation, launch, ADB, production data access, or a real model download.
