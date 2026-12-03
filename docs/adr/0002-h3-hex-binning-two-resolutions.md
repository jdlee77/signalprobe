# Bin Readings by position into H3 hexes at two fixed resolutions

GPS never repeats a spot exactly, so comparing coverage over months requires snapping Readings to a fixed grid. We tag every Reading at collection time with Uber H3 IDs at resolution 10 (~66 m edge, several Readings per pass at highway speed) and resolution 11 (~25 m edge, detail in towns), and choose which to map at display time. Binning is by position, not by time. Changing the grid later means re-tagging all history, so these two resolutions are fixed.
