package io.repaint.rangeresolver.api;

import org.immutables.value.Value;

/// A `repository name cooldown days;` statement, setting the cooldown of a named repository apart from its
/// declaration. The name `central` sets the cooldown of the built-in Maven Central repository.
@Value.Immutable
public abstract class AbstractRepositoryCooldown {
    AbstractRepositoryCooldown() {}

    /// The comments preceding the statement in the source script.
    ///
    /// @return the comment text, or an empty string if there were none.
    @Value.Parameter
    public abstract String comments();

    /// The grouping name of the repositories the cooldown applies to.
    ///
    /// @return the name.
    @Value.Parameter
    public abstract String name();

    /// The number of days a version must have been published in the named repositories before it is resolved.
    ///
    /// @return the cooldown in days.
    @Value.Parameter
    public abstract int cooldown();
}
