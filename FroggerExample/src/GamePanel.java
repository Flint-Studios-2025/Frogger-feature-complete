import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.util.*;
import java.awt.image.BufferedImage;

class GamePanel extends JPanel implements ActionListener, KeyListener {

    // =========================================================
    // 1) CONSTANTS & BOARD GEOMETRY
    // =========================================================
    static final int TILE = 40;
    static final int COLS = 16;
    static final int ROWS = 18;
    static final int WIDTH = COLS * TILE;
    static final int HEIGHT = ROWS * TILE;

    // Actor sizes (uniform)
    private static final int CAR_W    = TILE * 2;
    private static final int CAR_H    = TILE - 10;
    private static final int TRUCK_W  = TILE * 3;
    private static final int TRUCK_H  = TILE - 8;
    private static final int LOG_W    = TILE * 3;
    private static final int LOG_H    = TILE - 12;
    private static final int BIRD_W   = TILE - 8;
    private static final int BIRD_H   = TILE - 14;
    private static final int SNAKE_W  = (int)(TILE * 1.6);
    private static final int SNAKE_H  = TILE - 12;

    // Densities (used in L1 only)
    private double trafficScale = 1.6;
    private double logDensityScale = 1.4;
    private double critterDensityScale = 1.5;

    // Spacing
    private final int VEHICLE_MIN_GAP = TILE;
    private final int CRITTER_MIN_GAP = TILE/2;

    // Projectiles & scoring (L2/L3)
    private static final int KILL_SCORE = 25;

    // Combo
    private static final int COMBO_WINDOW_TICKS = 60; // ~1s @60fps

    // Level 2 (critter wave) — maintain 15–20 onscreen; win at 30 kills
    private static final int L2_KILL_TARGET   = 30;
    private static final int L2_MIN_ONSCREEN  = 15;
    private static final int L2_MAX_ONSCREEN  = 20;
    private static final double L2_BASE_SPEED = 2.0;
    private static final int    L2_SPAWN_EVERY = 12;
    private static final double L2_SPAWN_CHANCE = 0.98;
    private static final double L2_DOUBLE_CHANCE = 0.20;
    private static final double V_SPEED = 0.6;      // vertical wiggle speed
    private static final double FLIP_CHANCE = 0.01; // occasional side flip

    // Level 3 (road reach-top)
    private static final double L3_BASE_SPEED = 1.65;
    private static final int    L3_SPAWN_EVERY = 26;
    private static final double L3_SPAWN_CHANCE = 0.55;

    // Level 4 (river)
    private static final int    L4_LOG_SPAWN_EVERY = 32;
    private static final double L4_LOG_BASE_SPEED  = 1.55;
    private static final double L4_SPAWN_CHANCE    = 0.60;

    // Transition (“Next Level”)
    private static final int TRANSITION_FRAMES = 60; // ~1s

    // =========================================================
    // 2) LISTENER, STATE, POOLS
    // =========================================================
    interface GameListener {
        void onGameOver(int finalScore, String playerName);
        void onBackToMenu();
    }

    private final String playerName;
    private final GameListener listener;

    private final javax.swing.Timer timer;
    private final Frog frog;
    private final Random rng = new Random();

    // Pools
    private final java.util.List<Car> cars = new ArrayList<>();
    private final java.util.List<Truck> trucks = new ArrayList<>();
    private final java.util.List<Log> logs = new ArrayList<>();
    private final java.util.List<Bird> birds = new ArrayList<>();
    private final java.util.List<Snake> snakes = new ArrayList<>();
    private final java.util.List<Lane> roadLanes = new ArrayList<>();
    private final java.util.List<Lane> riverLanes = new ArrayList<>();
    private final java.util.List<Lane> critterLanes = new ArrayList<>();

    // Projectiles & hit puffs
    private final java.util.List<Projectile> shots = new ArrayList<>();
    private final java.util.List<Puff> puffs = new ArrayList<>();
    private long lastShotTick = -1000;

    // Owner lane for L2 wiggle; per-actor vertical direction
    private final IdentityHashMap<Object, Lane> ownerLane = new IdentityHashMap<>();
    private final IdentityHashMap<Object, Integer> vdir = new IdentityHashMap<>();

    // Global game state
    private int level = 1;
    private boolean levelTwo   = false;
    private boolean levelThree = false;
    private boolean levelFour  = false;

    private int lives = 3;
    private int ticks = 0;
    private boolean paused = false;
    private boolean showHelp = true;

    private int score = 0;
    private int bestRowY;

    // L2 counters
    private int l2Killed = 0;

    // Combo
    private int combo = 0;
    private int comboTimer = 0;

    // Transition
    private int transitionTicks = 0;
    private int nextLevelPending = 0;

    // =========================================================
    // 3) CONSTRUCTOR & LIFECYCLE
    // =========================================================
    GamePanel(String playerName, GameListener listener) {
        this.playerName = playerName;
        this.listener = listener;

        setPreferredSize(new Dimension(WIDTH, HEIGHT));
        setFocusable(true);
        setBackground(new Color(22,18,32));
        addKeyListener(this);

        frog = new Frog(WIDTH/2 - TILE/2, (ROWS-1)*TILE + 4);
        bestRowY = frog.y;

        timer = new javax.swing.Timer(16, this); // ~60fps
        timer.setCoalesce(true);
        timer.setInitialDelay(0);
        timer.start();

        setupLevel();
    }

    void start() { if (!timer.isRunning()) timer.start(); }
    void stop()  { if  (timer.isRunning())  timer.stop(); }
    @Override public void addNotify() { super.addNotify(); requestFocusInWindow(); }

    // =========================================================
    // 4) UTILITIES (math, puffs, rectangles)
    // =========================================================
    private double vary(double base, double factor) {
        double mult = 1.0 + (rng.nextDouble()*2 - 1) * factor;
        return base * mult;
    }
    private static double clamp(double v,double a,double b){ return Math.max(a, Math.min(b, v)); }

    private static class Puff {
        double x,y, r, vr;
        int life;
        Puff(double x,double y){ this.x=x; this.y=y; this.r=2; this.vr=0.9; this.life=16; }
        boolean update(){ r += vr; life--; return life>0; }
        void draw(Graphics2D g){
            int alpha = Math.max(0, Math.min(255, life*12));
            g.setColor(new Color(255,255,200, alpha));
            int d=(int)(r*2);
            g.fillOval((int)(x-r),(int)(y-r), d,d);
        }
    }

    private void spawnPuff(double x, double y) { for (int i=0;i<3;i++) puffs.add(new Puff(x, y)); }
    private void awardKillScore() {
        combo = Math.min(9, combo + 1);
        comboTimer = COMBO_WINDOW_TICKS;
        score += KILL_SCORE + combo * 5;
    }

    private Rectangle expand(Rectangle r, int gap){
        return new Rectangle(r.x-gap, r.y, r.width+2*gap, r.height);
    }

    // =========================================================
    // 5) LEVEL & TRANSITION SETUP
    // =========================================================
    private void setupLevel() {
        // clear all pools/state
        cars.clear(); trucks.clear(); logs.clear(); birds.clear(); snakes.clear();
        roadLanes.clear(); riverLanes.clear(); critterLanes.clear();
        shots.clear(); puffs.clear();
        ownerLane.clear(); vdir.clear();
        combo = 0; comboTimer = 0;

        levelTwo   = (level == 2);
        levelThree = (level == 3);
        levelFour  = (level == 4);

        if (levelTwo) {
            // L2: Critter Arena over grass rows 3..ROWS-3
            l2Killed = 0;
            for (int r = 3; r <= ROWS - 3; r++) {
                boolean right = (r % 2 == 0);
                critterLanes.add(new Lane(r * TILE, right ? L2_BASE_SPEED : -L2_BASE_SPEED, L2_SPAWN_EVERY));
            }
            resetFrog(false);
            repaint();
            return;
        }

        if (levelThree) {
            // L3: road lanes rows 3..ROWS-3 (reach top to advance)
            for (int r = 3; r <= ROWS - 3; r++) {
                boolean right = ((r % 2) == 1); // alternate
                double baseSpeed = L3_BASE_SPEED + ((r % 3) * 0.12);
                int spawnEvery = Math.max(16, L3_SPAWN_EVERY - ((r % 3) * 2));
                roadLanes.add(new Lane(r * TILE, right ? baseSpeed : -baseSpeed, spawnEvery));
            }
            // seed some vehicles
            Random rr = rng;
            for (Lane lane : roadLanes) {
                int target = 1 + (rr.nextDouble() < 0.6 ? 1 : 0);
                int seeded = 0, attempts = 0;
                while (seeded < target && attempts++ < 40) {
                    int y = lane.y + 5;
                    boolean truck = rr.nextDouble() < 0.35;
                    int w = truck ? TRUCK_W : CAR_W;
                    int h = truck ? TRUCK_H : CAR_H;
                    int x = rr.nextInt(WIDTH - w);
                    double sp = truck
                            ? vary(Math.copySign(Math.abs(lane.speed*0.9), lane.speed), 0.25)
                            : vary(lane.speed, 0.25);
                    if (laneHasSpaceFor(lane, x, y, w, h, VEHICLE_MIN_GAP)) {
                        if (truck) trucks.add(new Truck(x, y, w, h, sp));
                        else {
                            Car.Kind kind = (rr.nextDouble() < 0.5) ? Car.Kind.RED : Car.Kind.NORMAL;
                            cars.add(new Car(x, y, w, h, sp, kind));
                        }
                        seeded++;
                    }
                }
            }
            resetFrog(false);
            repaint();
            return;
        }

        if (levelFour) {
            // L4: water rows 3..ROWS-3, top/bottom 2 rows uglyGrass
            for (int r = 3; r <= ROWS - 3; r++) {
                boolean right = ((r % 2) == 0);
                double sp = L4_LOG_BASE_SPEED + ((r % 3) * 0.10);
                riverLanes.add(new Lane(r*TILE, right ? sp : -sp, L4_LOG_SPAWN_EVERY));
            }
            // seed a few logs
            for (Lane lane : riverLanes) {
                int toPlace = (rng.nextDouble() < 0.5) ? 1 : 0;
                int attempts = 0;
                while (toPlace > 0 && attempts++ < 20) {
                    int y = lane.y + 6, x = rng.nextInt(WIDTH-LOG_W);
                    if (logLaneHasSpaceFor(lane, x, y, LOG_W, LOG_H, TILE/2)) {
                        logs.add(new Log(x, y, LOG_W, LOG_H, lane.speed));
                        toPlace--;
                    }
                }
            }
            resetFrog(false);
            repaint();
            return;
        }

        // ===== LEVEL 1 =====
        // River: rows 2..4
        int[] riverRows = {4,3,2};
        for (int i = 0; i < riverRows.length; i++) {
            int row = riverRows[i];
            boolean right = (i % 2 == 0);
            double baseSpeed = 1.25 + 0.2 * i + (level-1) * 0.15;
            int spawnEvery = Math.max(48 - level*2 - i*2, 18);
            spawnEvery = (int)Math.round(spawnEvery * logDensityScale);
            riverLanes.add(new Lane(row*TILE, right ? baseSpeed : -baseSpeed, spawnEvery));
        }

        // Road: rows 6..11, lanes 1,3,5 → right; 2,4,6 → left
        int[] roadRowsTopDown = {6,7,8,9,10,11};
        for (int i = 0; i < roadRowsTopDown.length; i++) {
            int row = roadRowsTopDown[i];
            boolean dirRight = ((i % 2) == 0);
            double baseSpeed = 1.5 + 0.12 * i + (level-1) * 0.22;
            int spawnEvery = Math.max(34 - level*2 - i*2, 14);
            spawnEvery = (int)Math.round(spawnEvery * trafficScale);
            double signedSpeed = dirRight ? baseSpeed : -baseSpeed;
            roadLanes.add(new Lane(row*TILE, signedSpeed, spawnEvery));
        }

        // Critters: rows 14..16 (grass)
        int[] critterRows = {16,15,14};
        for (int i = 0; i < critterRows.length; i++) {
            int row = critterRows[i];
            boolean right = (i % 2 == 0);
            double baseSpeed = 1.4 + 0.2 * i + (level-1) * 0.12;
            int spawnEvery = Math.max(40 - level*2 - i, 16);
            spawnEvery = (int)Math.round(clamp(critterDensityScale,0.8,2.0) * spawnEvery);
            critterLanes.add(new Lane(row*TILE, right ? baseSpeed : -baseSpeed, spawnEvery));
        }

        // Seed road vehicles
        for (Lane lane : roadLanes) {
            int seeded = 0, attempts = 0;
            while (seeded < 2 && attempts++ < 40) {
                int y = lane.y + 5;
                boolean truck = rng.nextDouble() < 0.33;
                int w = truck ? TRUCK_W : CAR_W;
                int h = truck ? TRUCK_H : CAR_H;
                int x = rng.nextInt(WIDTH - w);
                double sp = truck
                        ? vary(Math.copySign(Math.abs(lane.speed*0.85), lane.speed), 0.25)
                        : vary(lane.speed, 0.25);
                if (laneHasSpaceFor(lane, x, y, w, h, VEHICLE_MIN_GAP)) {
                    if (truck) trucks.add(new Truck(x, y, w, h, sp));
                    else {
                        Car.Kind kind = (rng.nextDouble() < 0.5) ? Car.Kind.RED : Car.Kind.NORMAL;
                        cars.add(new Car(x, y, w, h, sp, kind));
                    }
                    seeded++;
                }
            }
        }

        // Seed logs
        for (Lane lane : riverLanes) {
            int toPlace = 2, attempts = 0;
            while (toPlace > 0 && attempts++ < 20) {
                int y = lane.y + 6, x = rng.nextInt(WIDTH-LOG_W);
                if (logLaneHasSpaceFor(lane, x, y, LOG_W, LOG_H, TILE/2)) {
                    logs.add(new Log(x, y, LOG_W, LOG_H, lane.speed));
                    toPlace--;
                }
            }
        }

        // Seed critters
        for (Lane lane : critterLanes) {
            int toPlace = 2, attempts = 0;
            while (toPlace > 0 && attempts++ < 20) {
                boolean bird = rng.nextBoolean();
                if (bird) {
                    int y = lane.y + 7, x = rng.nextInt(WIDTH-BIRD_W);
                    if (critterLaneHasSpaceFor(lane, x, y, BIRD_W, BIRD_H, CRITTER_MIN_GAP)) {
                        Bird b = new Bird(x, y, BIRD_W, BIRD_H, lane.speed*1.1);
                        birds.add(b);
                    }
                } else {
                    int y = lane.y + 6, x = rng.nextInt(WIDTH-SNAKE_W);
                    if (critterLaneHasSpaceFor(lane, x, y, SNAKE_W, SNAKE_H, CRITTER_MIN_GAP)) {
                        Snake s = new Snake(x, y, SNAKE_W, SNAKE_H, lane.speed*0.9);
                        snakes.add(s);
                    }
                }
                toPlace--;
            }
        }

        resetFrog(false);
    }

    private void resetFrog(boolean keepRowBonus) {
        if (!keepRowBonus) bestRowY = (ROWS-1)*TILE + 4;
        frog.x = WIDTH/2 - TILE/2;
        frog.y = (ROWS-1)*TILE + 4;
        frog.alive = true;
        repaint();
    }

    private void startTransitionTo(int nextLvl) {
        nextLevelPending = nextLvl;
        transitionTicks = TRANSITION_FRAMES;
    }

    // =========================================================
    // 6) MAIN UPDATE LOOP
    // =========================================================
    @Override public void actionPerformed(ActionEvent e) {
        // Transition freeze (only overlay counts down)
        if (transitionTicks > 0) {
            transitionTicks--;
            if (transitionTicks == 0 && nextLevelPending != 0) {
                level = nextLevelPending;
                nextLevelPending = 0;
                setupLevel();
            }
            repaint();
            return;
        }

        if (paused) { repaint(); return; }
        ticks++;

        // combo decay
        if (combo > 0) {
            comboTimer--;
            if (comboTimer <= 0) combo = 0;
        }

        // ---------- Spawns ----------
        if (!levelTwo && !levelThree && !levelFour) {
            // L1 spawns
            for (Lane lane : roadLanes) {
                if (ticks % lane.spawnEveryTicks == 0) {
                    boolean truck = rng.nextDouble() < 0.33;
                    int y = lane.y + 5;
                    if (truck) {
                        int w=TRUCK_W, h=TRUCK_H;
                        boolean right = lane.speed > 0;
                        int x = right ? -w - 12 : WIDTH + 12;
                        double sp = vary(Math.copySign(Math.abs(lane.speed*0.85), lane.speed), 0.25);
                        int enterX = right ? -w : WIDTH;
                        if (laneHasSpaceFor(lane, enterX, y, w, h, VEHICLE_MIN_GAP))
                            trucks.add(new Truck(x, y, w, h, sp));
                    } else {
                        int w=CAR_W, h=CAR_H;
                        boolean right = lane.speed > 0;
                        int x = right ? -w - 12 : WIDTH + 12;
                        Car.Kind kind = (rng.nextDouble()<0.5) ? Car.Kind.RED : Car.Kind.NORMAL;
                        double sp = vary(lane.speed, 0.25);
                        int enterX = right ? -w : WIDTH;
                        if (laneHasSpaceFor(lane, enterX, y, w, h, VEHICLE_MIN_GAP))
                            cars.add(new Car(x, y, w, h, sp, kind));
                    }
                }
            }
            for (Lane lane : riverLanes) {
                if (ticks % lane.spawnEveryTicks == 0 && rng.nextDouble() < 0.75) {
                    int y = lane.y + 6;
                    int x = lane.speed > 0 ? -LOG_W - 10 : WIDTH + 10;
                    if (logLaneHasSpaceFor(lane, x, y, LOG_W, LOG_H, TILE/3))
                        logs.add(new Log(x, y, LOG_W, LOG_H, lane.speed));
                }
            }
            for (Lane lane : critterLanes) {
                if (ticks % lane.spawnEveryTicks == 0 && rng.nextDouble() < 0.65) {
                    boolean bird = rng.nextBoolean();
                    if (bird) {
                        int y = lane.y + 7;
                        int x = lane.speed > 0 ? -BIRD_W - 10 : WIDTH + 10;
                        if (critterLaneHasSpaceFor(lane, x, y, BIRD_W, BIRD_H, CRITTER_MIN_GAP)) {
                            Bird b = new Bird(x, y, BIRD_W, BIRD_H, lane.speed*1.1);
                            birds.add(b);
                        }
                    } else {
                        int y = lane.y + 6;
                        int x = lane.speed > 0 ? -SNAKE_W - 10 : WIDTH + 10;
                        if (critterLaneHasSpaceFor(lane, x, y, SNAKE_W, SNAKE_H, CRITTER_MIN_GAP)) {
                            Snake s = new Snake(x, y, SNAKE_W, SNAKE_H, lane.speed*0.9);
                            snakes.add(s);
                        }
                    }
                }
            }
        } else if (levelTwo) {
            // L2 keep 15–20 on screen; win at 30 kills
            int alive = birds.size() + snakes.size();
            if (l2Killed >= L2_KILL_TARGET) {
                startTransitionTo(3);
                repaint();
                return;
            }
            for (Lane lane : critterLanes) {
                if (alive >= L2_MAX_ONSCREEN) break;
                boolean forceSpawn = (alive < L2_MIN_ONSCREEN);
                boolean tickOK = (ticks % lane.spawnEveryTicks == 0) && rng.nextDouble() < L2_SPAWN_CHANCE;
                if (forceSpawn || tickOK) {
                    int spawnsThisTick = 1 + ((forceSpawn && rng.nextDouble() < L2_DOUBLE_CHANCE) ? 1 : 0);
                    while (spawnsThisTick-- > 0 && alive < L2_MAX_ONSCREEN) {
                        boolean bird = rng.nextBoolean();
                        if (bird) {
                            int y = lane.y + 7;
                            int x = lane.speed > 0 ? -BIRD_W - 10 : WIDTH + 10;
                            if (critterLaneHasSpaceFor(lane, x, y, BIRD_W, BIRD_H, CRITTER_MIN_GAP)) {
                                Bird b = new Bird(x, y, BIRD_W, BIRD_H, lane.speed);
                                birds.add(b);
                                ownerLane.put(b, lane);
                                vdir.put(b, rng.nextBoolean()?1:-1);
                                alive++;
                            }
                        } else {
                            int y = lane.y + 6;
                            int x = lane.speed > 0 ? -SNAKE_W - 10 : WIDTH + 10;
                            if (critterLaneHasSpaceFor(lane, x, y, SNAKE_W, SNAKE_H, CRITTER_MIN_GAP)) {
                                Snake s = new Snake(x, y, SNAKE_W, SNAKE_H, lane.speed);
                                snakes.add(s);
                                ownerLane.put(s, lane);
                                vdir.put(s, rng.nextBoolean()?1:-1);
                                alive++;
                            }
                        }
                    }
                }
            }
        } else if (levelThree) {
            // L3 fewer spawns
            for (Lane lane : roadLanes) {
                if (ticks % lane.spawnEveryTicks == 0 && rng.nextDouble() < L3_SPAWN_CHANCE) {
                    boolean truck = rng.nextDouble() < 0.30;
                    int y = lane.y + 5;
                    if (truck) {
                        int w=TRUCK_W, h=TRUCK_H;
                        boolean right = lane.speed > 0;
                        int x = right ? -w - 12 : WIDTH + 12;
                        double sp = vary(Math.copySign(Math.abs(lane.speed*0.9), lane.speed), 0.25);
                        int enterX = right ? -w : WIDTH;
                        if (laneHasSpaceFor(lane, enterX, y, w, h, VEHICLE_MIN_GAP))
                            trucks.add(new Truck(x, y, w, h, sp));
                    } else {
                        int w=CAR_W, h=CAR_H;
                        boolean right = lane.speed > 0;
                        int x = right ? -w - 12 : WIDTH + 12;
                        Car.Kind kind = (rng.nextDouble()<0.5) ? Car.Kind.RED : Car.Kind.NORMAL;
                        double sp = vary(lane.speed, 0.25);
                        int enterX = right ? -w : WIDTH;
                        if (laneHasSpaceFor(lane, enterX, y, w, h, VEHICLE_MIN_GAP))
                            cars.add(new Car(x, y, w, h, sp, kind));
                    }
                }
            }
        } else if (levelFour) {
            // L4 logs fewer spawns
            for (Lane lane : riverLanes) {
                if (ticks % lane.spawnEveryTicks == 0 && rng.nextDouble() < L4_SPAWN_CHANCE) {
                    int y = lane.y + 6;
                    int x = lane.speed > 0 ? -LOG_W - 10 : WIDTH + 10;
                    if (logLaneHasSpaceFor(lane, x, y, LOG_W, LOG_H, TILE/3))
                        logs.add(new Log(x, y, LOG_W, LOG_H, lane.speed));
                }
            }
        }

        // ---------- Movement ----------
        cars.forEach(Car::update);
        trucks.forEach(Truck::update);
        logs.forEach(Log::update);
        birds.forEach(Bird::update);
        snakes.forEach(Snake::update);

        // L2 vertical wiggle & occasional horizontal flips
        if (levelTwo) {
            for (Bird b : birds) {
                Lane ln = ownerLane.get(b);
                if (ln != null) {
                    int dir = vdir.getOrDefault(b, 1);
                    b.y += dir * V_SPEED;
                    int minY = ln.y + 2;
                    int maxY = ln.y + TILE - b.h - 2;
                    if (b.y < minY) { b.y = minY; dir = 1; }
                    else if (b.y > maxY) { b.y = maxY; dir = -1; }
                    vdir.put(b, dir);
                    if (rng.nextDouble() < FLIP_CHANCE) b.speed = -b.speed;
                }
            }
            for (Snake s : snakes) {
                Lane ln = ownerLane.get(s);
                if (ln != null) {
                    int dir = vdir.getOrDefault(s, 1);
                    s.y += dir * (V_SPEED * 0.9);
                    int minY = ln.y + 2;
                    int maxY = ln.y + TILE - s.h - 2;
                    if (s.y < minY) { s.y = minY; dir = 1; }
                    else if (s.y > maxY) { s.y = maxY; dir = -1; }
                    vdir.put(s, dir);
                    if (rng.nextDouble() < FLIP_CHANCE) s.speed = -s.speed;
                }
            }
        }

        // keep vehicle spacing (L1 & L3)
        if (!levelTwo && !levelFour) resolveVehicleGapsSingleTrack();

        // ---------- Projectiles & collisions ----------
        if (levelTwo || levelThree) {
            for (Projectile p : shots) p.update();

            if (levelTwo) {
                // bullets vs critters
                for (Iterator<Projectile> itP = shots.iterator(); itP.hasNext();) {
                    Projectile p = itP.next();
                    Rectangle pb = p.bounds();
                    boolean hit = false;

                    for (Iterator<Bird> itB = birds.iterator(); itB.hasNext();) {
                        Bird b = itB.next();
                        if (b.bounds().intersects(pb)) {
                            itB.remove(); hit = true;
                            spawnPuff(b.x + b.w/2.0, b.y + b.h/2.0);
                            awardKillScore();
                            l2Killed++;
                            break;
                        }
                    }
                    if (!hit) {
                        for (Iterator<Snake> itS = snakes.iterator(); itS.hasNext();) {
                            Snake s = itS.next();
                            if (s.bounds().intersects(pb)) {
                                itS.remove(); hit = true;
                                spawnPuff(s.x + s.w/2.0, s.y + s.h/2.0);
                                awardKillScore();
                                l2Killed++;
                                break;
                            }
                        }
                    }
                    if (hit) itP.remove();
                }

                if (l2Killed >= L2_KILL_TARGET) {
                    startTransitionTo(3);
                    repaint();
                    return;
                }
            }

            // L3 bullet vs vehicles (fun/score)
            if (levelThree) {
                for (Iterator<Projectile> itP = shots.iterator(); itP.hasNext();) {
                    Projectile p = itP.next();
                    Rectangle pb = p.bounds();
                    boolean hit = false;

                    for (Iterator<Car> itC = cars.iterator(); itC.hasNext();) {
                        Car c = itC.next();
                        if (c.bounds().intersects(pb)) {
                            itC.remove(); hit = true;
                            spawnPuff(c.x + c.w/2.0, c.y + c.h/2.0);
                            awardKillScore();
                            break;
                        }
                    }
                    if (!hit) {
                        for (Iterator<Truck> itT = trucks.iterator(); itT.hasNext();) {
                            Truck t = itT.next();
                            if (t.bounds().intersects(pb)) {
                                itT.remove(); hit = true;
                                spawnPuff(t.x + t.w/2.0, t.y + t.h/2.0);
                                awardKillScore();
                                break;
                            }
                        }
                    }
                    if (hit) itP.remove();
                }
            }

            // trim bullets
            shots.removeIf(p -> p.offscreen(WIDTH, HEIGHT));
        }

        // off-screen trims
        cars.removeIf(c -> c.x < -c.w - 60 || c.x > WIDTH + 60);
        trucks.removeIf(t -> t.x < -t.w - 60 || t.x > WIDTH + 60);
        logs.removeIf(l -> l.x < -l.w - 60 || l.x > WIDTH + 60);
        birds.removeIf(b -> b.x < -b.w - 60 || b.x > WIDTH + 60);
        snakes.removeIf(s -> s.y > HEIGHT + 60 || s.x < -s.w - 60 || s.x > WIDTH + 60);

        frog.update();

        // Row bonus (L1 only)
        if (!levelTwo && !levelThree && !levelFour && frog.y < bestRowY) {
            int rowsUp = (bestRowY - frog.y) / TILE;
            if (rowsUp > 0) { score += rowsUp * 10; bestRowY = frog.y; }
        }

        // Per-level collision rules
        if (!levelTwo && !levelThree && !levelFour) {
            // L1: vehicles/critter hits
            Rectangle fr = frog.bounds();
            for (Car c : cars)     if (c.bounds().intersects(fr)) { die(); repaint(); return; }
            for (Truck t : trucks) if (t.bounds().intersects(fr)) { die(); repaint(); return; }
            for (Bird b : birds)   if (b.bounds().intersects(fr)) { die(); repaint(); return; }
            for (Snake s : snakes) if (s.bounds().intersects(fr)) { die(); repaint(); return; }

            // L1 river: must be on log; carry frog with log
            boolean inRiver = frog.y >= 2*TILE && frog.y < 5*TILE;
            if (inRiver) {
                boolean onLog = false; double carry = 0;
                for (Log l : logs) if (l.bounds().intersects(fr)) { onLog = true; carry = l.speed; break; }
                if (!onLog) { die(); repaint(); return; }
                frog.x += carry;
                frog.clampToBoard(WIDTH);
            }

            // Reached top → L2
            if (frog.y <= TILE) {
                score += 100;
                startTransitionTo(2);
                repaint();
                return;
            }
        } else if (levelTwo) {
            Rectangle fr = frog.bounds();
            for (Bird b : birds)   if (b.bounds().intersects(fr)) { die(); repaint(); return; }
            for (Snake s : snakes) if (s.bounds().intersects(fr)) { die(); repaint(); return; }
        } else if (levelThree) {
            Rectangle fr = frog.bounds();
            for (Car c : cars)     if (c.bounds().intersects(fr)) { die(); repaint(); return; }
            for (Truck t : trucks) if (t.bounds().intersects(fr)) { die(); repaint(); return; }
            if (frog.y <= TILE) {
                score += 150;
                startTransitionTo(4);
                repaint();
                return;
            }
        } else if (levelFour) {
            // L4 river: include bottom-most water row; carry frog
            Rectangle fr = frog.bounds();
            boolean inRiver = frog.y >= 3*TILE && frog.y < (ROWS-2)*TILE; // FIXED bound
            if (inRiver) {
                boolean onLog = false; double carry = 0;
                for (Log l : logs) if (l.bounds().intersects(fr)) { onLog = true; carry = l.speed; break; }
                if (!onLog) { die(); repaint(); return; }
                frog.x += carry;
                frog.clampToBoard(WIDTH);
            }
            // Win
            if (frog.y <= TILE) {
                if (listener != null) listener.onGameOver(score + 250, playerName);
                return;
            }
        }

        repaint();
    }

    private void die() {
        if (!frog.alive) return;
        frog.alive = false; lives--; score = Math.max(0, score - 25);
        combo = 0; comboTimer = 0;
        if (lives <= 0) {
            if (listener != null) listener.onGameOver(score, playerName);
            return;
        }
        setupLevel();
    }

    // =========================================================
    // 7) RENDERING
    // =========================================================
    @Override protected void paintComponent(Graphics g0) {
        super.paintComponent(g0);
        Graphics2D g = (Graphics2D) g0;
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);

        // HUD bar
        g.setColor(new Color(22,18,32));
        g.fillRect(0,0,WIDTH,TILE);
        g.setColor(Color.WHITE);
        g.setFont(g.getFont().deriveFont(Font.BOLD,18f));
        String hdr = "Frogger's Revenge — Level: "+level+" | Lives: "+lives+" | Score: "+score+" | Player: "+playerName+"";
        if (paused) hdr += "   [PAUSED]";
        g.drawString(hdr, 10, 26);

        // Level layers & actors
        if (levelThree) {
            // top 2 & bottom 2 goal tiles; rest roads
            for (int r = 1; r < ROWS; r++) {
                boolean topGoal = (r == 1 || r == 2);
                boolean bottomGoal = (r == ROWS - 2 || r == ROWS - 1);
                if (topGoal || bottomGoal) drawRow(g, r, Assets.tileGoal(), new Color(72,160,72));
                else                        drawRow(g, r, Assets.tileRoad(), new Color(56,56,56));
            }
            BufferedImage mark = Assets.tileRoadMark();
            if (mark != null) {
                for (Lane lane : roadLanes)
                    for (int x=0;x<WIDTH;x+=TILE)
                        g.drawImage(mark, x, lane.y + TILE/2 - 2, TILE, 4, null);
            }
            trucks.forEach(t -> t.draw(g));
            cars.forEach(c -> c.draw(g));
            for (Projectile p : shots) p.draw(g);
            for (Puff pf : puffs) pf.draw(g);
            frog.draw(g);

            if (showHelp) {
                String[] lines = {
                    "Level 3 — Traffic Smasher",
                    "Arrows: move  |  S: shoot  |  H: help  |  ESC: menu",
                    "Reach the top to unlock Level 4"
                };
                drawHelpBox(g, lines, 560, 120);
            }
            if (transitionTicks > 0) drawTransitionOverlay(g, (nextLevelPending != 0) ? nextLevelPending : (level+1));
            return;
        }

        if (levelTwo) {
            // top/bottom 2 uglyGrass; middle grass
            for (int r = 1; r < ROWS; r++) {
                if (r <= 2 || r >= ROWS - 2) drawRow(g, r, Assets.tileuglyGrass(), new Color(120,160,80));
                else                          drawRow(g, r, Assets.tileGrass(), new Color(72,160,72));
            }
            birds.forEach(b -> b.draw(g));
            snakes.forEach(s -> s.draw(g));
            for (Projectile p : shots) p.draw(g);
            for (Puff pf : puffs) pf.draw(g);
            frog.draw(g);

            if (showHelp) {
                String[] lines = {
                    "Level 2 — Critter Destroyer",
                    "Kill " + L2_KILL_TARGET + " critters to win.",
                    "Arrows: move  |  S: shoot  |  H: help  |  ESC: menu",
                    "15–20 critters on screen until victory"
                };
                drawHelpBox(g, lines, 600, 120);
            }
            if (transitionTicks > 0) drawTransitionOverlay(g, (nextLevelPending != 0) ? nextLevelPending : (level+1));
            return;
        }

        if (levelFour) {
            // top/bottom uglyGrass; middle water
            for (int r = 1; r < ROWS; r++) {
                if (r <= 2 || r >= ROWS - 2) drawRow(g, r, Assets.tileuglyGrass(), new Color(120,160,80));
                else                          drawRow(g, r, Assets.tileWater(), new Color(40,88,152));
            }
            logs.forEach(l -> l.draw(g));
            for (Projectile p : shots) p.draw(g);
            for (Puff pf : puffs) pf.draw(g);
            frog.draw(g);

            if (showHelp) {
                String[] lines = {
                    "Level 4 — River Run",
                    "Ride logs across the water. Arrows: move  |  H: help  |  ESC: menu",
                    "Reach the top to win!"
                };
                drawHelpBox(g, lines, 600, 120);
            }
            if (transitionTicks > 0) drawTransitionOverlay(g, (nextLevelPending != 0) ? nextLevelPending : (level+1));
            return;
        }

        // Level 1
        drawRow(g, 1, Assets.tileGoal(),  new Color(72,160,72));
        for (int r=2;r<=4;r++) drawRow(g, r, Assets.tileWater(), new Color(40,88,152));
        for (int r=6;r<=11;r++) drawRow(g, r, Assets.tileRoad(),  new Color(56,56,56));
        for (int r=14;r<=16;r++) drawRow(g, r, Assets.tileGrass(), new Color(72,160,72));
        drawRow(g, ROWS-1, Assets.tileStart(), new Color(72,160,72));

        BufferedImage mark = Assets.tileRoadMark();
        if (mark != null) {
            for (Lane lane : roadLanes)
                for (int x=0;x<WIDTH;x+=TILE)
                    g.drawImage(mark, x, lane.y + TILE/2 - 2, TILE, 4, null);
        } else {
            g.setColor(new Color(236,214,96));
            for (Lane lane : roadLanes)
                for (int x=0;x<WIDTH;x+=60) g.fillRect(x, lane.y + TILE/2 - 1, 30, 2);
        }

        logs.forEach(l -> l.draw(g));
        trucks.forEach(t -> t.draw(g));
        cars.forEach(c -> c.draw(g));
        birds.forEach(b -> b.draw(g));
        snakes.forEach(s -> s.draw(g));
        frog.draw(g);

        if (showHelp) {
            String[] lines = {"Level 1 — Why did the frog cross the road?",
                              "Arrow: move  |  P pause  |  H help  |  ESC menu",
                              "Reach the top or press Z to unlock Level 2"};
            drawHelpBox(g, lines, 420, 100);
        }

        if (transitionTicks > 0) drawTransitionOverlay(g, (nextLevelPending != 0) ? nextLevelPending : (level+1));
    }

    private void drawHelpBox(Graphics2D g, String[] lines, int w, int h){
        int x=WIDTH/2-w/2, y=HEIGHT/2-h/2;
        g.setColor(new Color(0,0,0,180)); g.fillRect(x,y,w,h);
        g.setColor(Color.WHITE); g.drawRect(x,y,w,h);
        int yy=y+26; g.setFont(g.getFont().deriveFont(Font.PLAIN,16f));
        for (String line:lines){ g.drawString(line, x+12, yy); yy+=22; }
    }

    private void drawTransitionOverlay(Graphics2D g, int nextLvlNumber) {
        g.setColor(new Color(0,0,0,200));
        g.fillRect(0, 0, WIDTH, HEIGHT);
        g.setColor(Color.WHITE);
        g.setFont(g.getFont().deriveFont(Font.BOLD, 36f));
        String title = "Next Level";
        FontMetrics fm = g.getFontMetrics();
        int tx = (WIDTH - fm.stringWidth(title)) / 2;
        int ty = HEIGHT / 2 - 10;
        g.drawString(title, tx, ty);

        g.setFont(g.getFont().deriveFont(Font.PLAIN, 18f));
        String sub = "Level " + nextLvlNumber;
        int sx = (WIDTH - g.getFontMetrics().stringWidth(sub)) / 2;
        g.drawString(sub, sx, ty + 28);
    }

    private void drawRow(Graphics2D g, int row, BufferedImage tile, Color fallback) {
        int y = row * TILE;
        if (tile != null) {
            for (int c=0;c<COLS;c++) g.drawImage(tile, c*TILE, y, TILE, TILE, null);
        } else {
            g.setColor(fallback);
            g.fillRect(0, y, WIDTH, TILE);
        }
    }

    // =========================================================
    // 8) INPUT
    // =========================================================
    @Override public void keyPressed(KeyEvent e) {
        // Block input during transition, allow ESC
        if (transitionTicks > 0) {
            if (e.getKeyCode() == KeyEvent.VK_ESCAPE && listener != null) listener.onBackToMenu();
            return;
        }

        switch (e.getKeyCode()) {
            case KeyEvent.VK_LEFT  -> frog.nudge(-TILE, 0);
            case KeyEvent.VK_RIGHT -> frog.nudge(TILE, 0);
            case KeyEvent.VK_UP    -> frog.nudge(0, -TILE);
            case KeyEvent.VK_DOWN  -> frog.nudge(0, TILE);
            case KeyEvent.VK_P     -> paused = !paused;
            case KeyEvent.VK_H     -> showHelp = !showHelp;
            case KeyEvent.VK_S     -> { if (levelTwo || levelThree) fireProjectile(); }
            case KeyEvent.VK_Z     -> {
                // Skip via transition
                if (!levelTwo && !levelThree && !levelFour) { startTransitionTo(2); }
                else if (levelTwo)                           { startTransitionTo(3); }
                else if (levelThree)                         { startTransitionTo(4); }
            }
            case KeyEvent.VK_ESCAPE-> { if (listener != null) listener.onBackToMenu(); }
        }
    }
    @Override public void keyReleased(KeyEvent e) {}
    @Override public void keyTyped(KeyEvent e) {}

    // =========================================================
    // 9) SHOOTING
    // =========================================================
    private void fireProjectile() {
        if (ticks - lastShotTick < 10) return; // ~6 shots/sec
        lastShotTick = ticks;

        int dirX = 0, dirY = -1; // default upward
        try {
            dirX = frog.facingDX();
            dirY = frog.facingDY();
            if (dirX == 0 && dirY == 0) dirY = -1;
        } catch (Throwable ignore) {}

        double speed = 8.0;
        double vx = dirX * speed;
        double vy = -dirY * speed; // invert Y (screen coords)

        int cx = frog.x + (frog.w / 2) - 5;
        int cy = frog.y + (frog.h / 2) - 5;
        int muzzle = 10;
        int spawnX = cx + (int)(dirX * muzzle);
        int spawnY = cy - (int)(dirY * muzzle);

        shots.add(new Projectile(spawnX, spawnY, vx, vy));
    }

    // =========================================================
    // 10) SPACING / OVERLAP HELPERS
    // =========================================================
    private boolean laneHasSpaceFor(Lane lane, int x, int y, int w, int h, int gap) {
        Rectangle cand = new Rectangle(x,y,w,h);
        for (Car c : cars)     if (Math.abs(c.y - y) < 2 && expand(c.bounds(), gap).intersects(cand)) return false;
        for (Truck t : trucks) if (Math.abs(t.y - y) < 2 && expand(t.bounds(), gap).intersects(cand)) return false;
        return true;
    }
    private boolean logLaneHasSpaceFor(Lane lane, int x, int y, int w, int h, int gap) {
        Rectangle cand = new Rectangle(x,y,w,h);
        for (Log l : logs) if (Math.abs(l.y - lane.y) < TILE/2 && expand(l.bounds(), gap).intersects(cand)) return false;
        return true;
    }
    private boolean critterLaneHasSpaceFor(Lane lane, int x, int y, int w, int h, int gap) {
        Rectangle cand = new Rectangle(x,y,w,h);
        for (Bird b : birds) if (Math.abs(b.y - lane.y) < TILE/2 && expand(b.bounds(), gap).intersects(cand)) return false;
        for (Snake s : snakes) if (Math.abs(s.y - lane.y) < TILE/2 && expand(s.bounds(), gap).intersects(cand)) return false;
        return true;
    }

    private void resolveVehicleGapsSingleTrack() {
        for (Lane lane : roadLanes) {
            int laneY = lane.y + 5;
            ArrayList<Object> objs = new ArrayList<>();
            for (Car c : cars)     if (Math.abs(c.y - laneY) <= 2) objs.add(c);
            for (Truck t : trucks) if (Math.abs(t.y - laneY) <= 2) objs.add(t);
            if (objs.size() < 2) continue;

            objs.sort((a,b)->Double.compare(getX(a), getX(b)));

            for (int i=0;i<objs.size()-1;i++){
                Object A = objs.get(i);
                Object B = objs.get(i+1);
                Rectangle ra = bounds(A), rb = bounds(B);

                int needed = (ra.x + ra.width + VEHICLE_MIN_GAP) - rb.x;
                if (needed > 0) {
                    double sa = getSpeed(A);
                    double sb = getSpeed(B);
                    if (Math.signum(sa) == Math.signum(sb)) {
                        if (sa > 0) setX(B, getX(B) + needed);
                        else        setX(A, getX(A) - needed);
                    } else {
                        setX(A, getX(A) - needed/2.0);
                        setX(B, getX(B) + needed/2.0);
                    }
                }
            }
        }
    }

    private double getX(Object o){ return (o instanceof Car) ? ((Car)o).x : ((Truck)o).x; }
    private void   setX(Object o, double v){ if (o instanceof Car) ((Car)o).x=v; else ((Truck)o).x=v; }
    private double getSpeed(Object o){ return (o instanceof Car) ? ((Car)o).speed : ((Truck)o).speed; }
    private Rectangle bounds(Object o){
        if (o instanceof Car c)   return c.bounds();
        if (o instanceof Truck t) return t.bounds();
        return new Rectangle();
    }

    // =========================================================
    // 11) DATA CLASSES
    // =========================================================
    static class Lane {
        final int y;
        final double speed;
        final int spawnEveryTicks;
        Lane(int y, double speed, int spawnEveryTicks){
            this.y = y; this.speed = speed; this.spawnEveryTicks = spawnEveryTicks;
        }
    }
}
