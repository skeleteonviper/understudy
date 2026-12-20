# 14. Run a pilot

A pilot answers one question: is one of your user tasks routine enough to hand over? Nothing is automated while you find out.

## Pick the task

Good candidates have all of these:

- at least 50 decisions a week, so that the evidence is there within about a month;
- two to five possible outcomes, stored in one process variable;
- inputs a person really decides by, available as process variables;
- a wrong decision that can be noticed and corrected.

Leave out tasks where people mostly write free text or decide by things the process does not know.

## Four steps

| | What you do | What you get |
|---|---|---|
| 1. Connect, half a day | Run Understudy next to a test or production cluster and add its [global listener](05-configuration.md) | Volume and handling time of every user task |
| 2. Watch | Name the task, its inputs and its outcome. Reserve sensitive outcomes for people with `people-only` | After 60 decisions, a first set of rules you can read |
| 3. Prove | Let it predict in shadow. Review the cases where it disagrees with a person | A yes or a no, with the evidence |
| 4. Decide | Read the proposal with the process owner. Deploy it, or stop | Routine cases run by themselves, 5% still checked by people |

A "no" is a result too: it tells you that the task needs more inputs, or people.

## Before you start

- **Data:** Understudy stores only the variables you list, in your own database. Nothing leaves your network unless you switch on the text reader with an outside model.
- **Leaving:** remove the listener and stop the service. Your processes do not change before step 4, and after it one call sends every case back to people.
- **People:** tell the team what is measured. It is the task, not how well each person works.
- **Changes:** tell the team to announce changes to the process. Understudy pauses when the model changes, but it cannot see a changed calculation behind it ([details](07-graduation-and-safety.md#changing-the-process-after-graduation)).
- **Approval:** involve compliance early when the decision affects customers, and use the [stricter profile](07-graduation-and-safety.md#how-strict-should-it-be).

Questions, or a pilot you would like to talk about: [open an issue](https://github.com/skeleteonviper/understudy/issues).
