package io.vanillabp.cockpit.mongo.changestreams;

import org.bson.Document;
import org.springframework.data.mongodb.core.mapping.event.AfterConvertCallback;
import org.springframework.data.mongodb.core.mapping.event.AfterSaveCallback;
import org.springframework.data.mongodb.core.mapping.event.BeforeSaveCallback;
import org.springframework.stereotype.Component;

/**
 * Puts the mark of {@link LostSight} into every save by which somebody loses the sight of a user
 * task or a case. Every save changes an entity which was read before, so the state before the
 * change is at hand and costs no additional read. The version check of the save makes sure that it
 * is the state the save replaces.
 *
 * <p>It is a callback of Spring Data and no code of the services, so no save can forget it, a bulk
 * change or a save of the application's own included. An update which sends no entity does not pass
 * here and marks itself.
 */
@Component
public class LostSightCallbacks implements AfterConvertCallback<Object>, BeforeSaveCallback<Object>, AfterSaveCallback<Object> {

  /** Creates the callbacks. Spring creates them as one bean. */
  public LostSightCallbacks() {
  }

  @Override
  public Object onAfterConvert(
      final Object entity,
      final Document document,
      final String collection) {

    return rememberedAsStored(entity);

  }

  @Override
  public Object onBeforeSave(
      final Object entity,
      final Document document,
      final String collection) {

    if ((entity instanceof RemembersWhoSeesIt seen) && seen.somebodyLostSightOfIt()) {
      LostSight.markIn(document);
    }
    return entity;

  }

  /** The entity may be changed and saved again without being read in between. */
  @Override
  public Object onAfterSave(
      final Object entity,
      final Document document,
      final String collection) {

    return rememberedAsStored(entity);

  }

  private static Object rememberedAsStored(
      final Object entity) {

    if (entity instanceof RemembersWhoSeesIt seen) {
      seen.rememberWhoSeesIt();
    }
    return entity;

  }

}
