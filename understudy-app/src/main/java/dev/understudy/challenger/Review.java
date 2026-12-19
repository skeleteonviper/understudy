package dev.understudy.challenger;

/**
 * Who was right when the challenger and the person disagreed, in the judgement of a second person.
 * People make mistakes too, so a disagreement alone does not say which of the two was wrong.
 */
public enum Review {
  PERSON,
  /** The person's decision was a mistake: the case counts as agreement in the evidence. */
  CHALLENGER
}
