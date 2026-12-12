# Scene contract fixtures

`scene-v1.txt` is the exact output of `Board3DScene.encode()` on the JVM for this scene:

- a white king on e1 at (0.5, 0, 3.5), rotation 0°
- a black knight on g8 at (2.5, 0.25, -3.5), mid-hop, rotation 180°
- e1 highlighted with the GOOD tone

Two tests read it: `Board3DSceneContractTest` in chess-core (the Kotlin encoder must still produce
it) and `test/scene-contract.test.js` here (the renderer must still parse it). Change the file only
together with `SCENE_CONTRACT_VERSION` in `src/scene-contract.js`.
