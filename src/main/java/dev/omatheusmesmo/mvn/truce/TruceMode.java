package dev.omatheusmesmo.mvn.truce;

enum TruceMode {
    /** On, except in continuous integration, where the build usually has the machine for itself. */
    AUTO,
    ON,
    OFF
}
