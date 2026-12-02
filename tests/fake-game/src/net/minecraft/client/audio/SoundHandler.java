package net.minecraft.client.audio;

public class SoundHandler {
    public void playSound(ISound sound) {
        System.out.println("GAME SOUND " + sound.getSoundLocation() + " " + ((PositionedSoundRecord) sound).pitch
                + " on " + Thread.currentThread().getName());
    }
}
