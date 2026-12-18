# Spec source

Rebuild the PDF after editing build.py or brand.json:

    pip install reportlab
    python3 docs/spec/build.py docs/spec/brand.json docs/Ratcomms-Spec.pdf
    python3 docs/spec/build_vehicle.py docs/spec/brand.json docs/Ratwire-Spec.pdf
    python3 docs/spec/feature_map.py docs/spec/features.json docs/Feature-Map.pdf

- `build.py`, `build_vehicle.py`: the specifications. Design decisions (Appendix A) and planned features (Appendix B) are in `build.py`.
- `roadmap.json`, `roadmap_vehicle.json`: the summary, roadmap, decisions still to make and risks at the front of each.
- `roadmap.py`: how the front pages look, and the list of statuses.
- `brand.json`: product names.
- `features.json`: every feature, its status and how to test it. The app's Feature map and `Feature-Map.pdf` (`feature_map.py`) both come from it.
