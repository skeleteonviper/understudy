package dev.understudy.routing;

import dev.understudy.domain.ProcessContract;

/** Where a case of a graduated task goes: to the learned decision or to a person. */
public enum Route {
  AUTO(ProcessContract.ROUTE_AUTO),
  HUMAN(ProcessContract.ROUTE_HUMAN);

  private final String value;

  Route(String value) {
    this.value = value;
  }

  /** The value of {@link ProcessContract#VARIABLE_ROUTE} the generated BPMN branches on. */
  public String value() {
    return value;
  }
}
