package dev.omatheusmesmo.mvn.truce;

enum ReportMode {
    /** One line for agents, and for people only when the build had to wait. */
    AUTO,
    /** Also lists the steps that used the most memory. */
    ON,
    OFF
}
