/**
 * What's going on in the game: you and your inventory, the players and entities around you, blocks,
 * the tab list and the sidebar.
 * Everything is a snapshot taken when you ask for it; ask again for fresh values (e.g. every tick).
 * Read it on the client thread (event handlers and scheduler tasks run there).
 */
package prism.api.game;
