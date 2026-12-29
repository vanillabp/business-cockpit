package io.vanillabp.cockpit.mongo.changestreams;

/**
 * An entity only some users may see, which remembers who could see it when it was read. So a save
 * can tell whether somebody lost the sight of it, without reading the stored state again.
 */
public interface RemembersWhoSeesIt {

  /** Remembers who sees the entity as it is now. */
  void rememberWhoSeesIt();

  /**
   * Whether somebody who could see the entity when it was remembered cannot see it any more. An
   * entity which was never stored has nobody to lose.
   *
   * @return {@code true} if somebody lost the sight of it
   */
  boolean somebodyLostSightOfIt();

}
