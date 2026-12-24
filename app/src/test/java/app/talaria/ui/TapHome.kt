package app.talaria.ui

import app.talaria.home.HomeFace
import app.talaria.home.HomeSurfaces
import app.talaria.home.HomeWidget
import org.robolectric.Shadows.shadowOf

/** A tap on the widget as it was drawn with [face]: its own intent, taken as the activity takes it. */
internal fun tapHome(h: UiHarness, face: HomeFace) { h.graph.homeRequest.value = HomeSurfaces.requested(shadowOf(HomeWidget.open(h.context, face)).savedIntent) }
