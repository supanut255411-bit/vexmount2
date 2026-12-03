package dev.vexmount.ai;

/** One navigator per movement category; each mount owns its own MountBrain, so nothing is shared. */
public interface MountNavigation {
    Steer step(NavContext c);
}
