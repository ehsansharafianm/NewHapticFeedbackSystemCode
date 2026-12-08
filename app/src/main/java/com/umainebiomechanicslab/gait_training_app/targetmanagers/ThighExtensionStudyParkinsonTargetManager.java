package com.umainebiomechanicslab.gait_training_app.targetmanagers;

import com.umainebiomechanicslab.gait_training_app.FileManager;
import com.umainebiomechanicslab.gait_training_app.studymanagers.ParkinsonThighExtensionStudyManager;
import com.umainebiomechanicslab.gait_training_app.trials.ParkinsonThighExtensionStudyTrial;
import com.umainebiomechanicslab.gait_training_app.userinterfaces.ParkinsonThighExtensionStudyUI;

import java.util.Arrays;
import java.util.Locale;

/*
 * Target manager for the Parkinson study.
 *
 * This is the SAME as the Aim 2 target manager except that the left and right legs each get
 * their OWN target. In Aim 2 a single target is generated from the combined (left+right)/2
 * baseline average and applied to both legs, and a single 40-step window (20 per leg) drives a
 * single target increase. Here each leg is fully independent:
 *
 *   - Each leg's target is generated from THAT leg's own baseline average.
 *   - Feedback compares each leg's PTE against that leg's own target.
 *   - The "80% of recent steps met target -> raise target" progression is tracked per leg
 *     (each leg has its own 20-step window and raises its own target independently).
 *
 * The public method signatures are identical to the Aim 2 target manager, so the study manager
 * and thigh-IMU algorithm use it exactly the same way.
 */
public class ThighExtensionStudyParkinsonTargetManager {

    //Declare Study Manager and UI objects
    private final ParkinsonThighExtensionStudyManager parkinsonThighExtensionStudyManager;
    private final ParkinsonThighExtensionStudyUI parkinsonThighExtensionStudyUI;

    //Declare File Manager
    private final FileManager fileManager;

    //Declare Millisecond Durations For Feedback
    public final int FEEDBACK_DURATION_MS = 500;

    //Number of recent steps (per leg) used to decide whether the target should increase
    private static final int STEPS_PER_LEG = 20;

    //The IMU name used for each leg (matches the names created in the study manager)
    private static final String LEFT_THIGH_IMU_NAME = "Left Thigh IMU";
    private static final String RIGHT_THIGH_IMU_NAME = "Right Thigh IMU";

    //Per-leg target values (current/low/high) - left leg
    private double leftPeakThighAngleTarget, leftLowPeakThighAngleTarget, leftHighPeakThighAngleTarget;

    //Per-leg target values (current/low/high) - right leg
    private double rightPeakThighAngleTarget, rightLowPeakThighAngleTarget, rightHighPeakThighAngleTarget;

    //Per-leg flag: has this leg's target already been increased during this trial
    private boolean leftHasTargetIncreased, rightHasTargetIncreased;

    //Per-leg arrays storing whether the last 20 steps met the target (one array per leg)
    private final boolean[] leftLast20Steps;
    private final boolean[] rightLast20Steps;

    public ThighExtensionStudyParkinsonTargetManager(ParkinsonThighExtensionStudyManager parkinsonThighExtensionStudyManager, ParkinsonThighExtensionStudyUI parkinsonThighExtensionStudyUI, FileManager fileManager){

        this.parkinsonThighExtensionStudyManager = parkinsonThighExtensionStudyManager;
        this.parkinsonThighExtensionStudyUI = parkinsonThighExtensionStudyUI;
        this.fileManager = fileManager;

        //Initialize both per-leg step windows to 20 values, all false at the beginning
        leftLast20Steps = new boolean[STEPS_PER_LEG];
        rightLast20Steps = new boolean[STEPS_PER_LEG];
        Arrays.fill(leftLast20Steps, false);
        Arrays.fill(rightLast20Steps, false);

    }

    public boolean onPTEAngleDetected(double angle, String nameOfIMU, int sampleNumber, String feedbackType, ParkinsonThighExtensionStudyTrial trial, boolean allowFeedback){

        boolean feedbackGiven = false;
        boolean targetMet;

        //Decide which leg this PTE belongs to and use that leg's own target
        boolean isLeft = nameOfIMU.contains("Left");
        double legTarget = isLeft ? leftPeakThighAngleTarget : rightPeakThighAngleTarget;

        //If trial is not null, Log this leg's current target angle to the Thigh Extension Study Trial.
        //Recorded for EVERY detected stride (even during the steady-state warm-up before feedback
        //begins) so the CSV target column stays aligned with the PTE column.
        if(trial != null){
            trial.appendToGaitParameterArrayList(nameOfIMU, "TargetAngle", legTarget);
        }

        //During the steady-state warm-up, do NOT give feedback or advance this leg's target-
        //progression window. This keeps feedback behavior identical to before (feedback only after
        //warm-up), per leg.
        if(!allowFeedback){
            return false;
        }

        //Check to see if the angle doesn't meet this leg's target angle (not negative enough)
        if(angle > legTarget){

            targetMet = false;

            //If feedbackType is Error, send back feedback
            if(feedbackType.contains("Error")){

                //Send back feedback to the user (to the leg associated with the IMU)
                parkinsonThighExtensionStudyManager.sendHapticFeedback(nameOfIMU, "B?delay=" + FEEDBACK_DURATION_MS);

                //Set feedbackGiven to true
                feedbackGiven = true;

            }
        }
        else{

            //Change targetMet to true
            targetMet = true;

            //If feedbackType is Positive, send back feedback
            if(feedbackType.contains("Positive")){

                //Send back feedback to the user (to the leg associated with the IMU)
                parkinsonThighExtensionStudyManager.sendHapticFeedback(nameOfIMU, "B?delay=" + FEEDBACK_DURATION_MS);

                //Set feedbackGiven to true
                feedbackGiven = true;

            }
        }

        //Advance this leg's last-20-steps array one space (dropping the last one)
        boolean[] legLast20Steps = isLeft ? leftLast20Steps : rightLast20Steps;
        for(int i = (legLast20Steps.length-1); i > 0; i--){
            legLast20Steps[i] = legLast20Steps[i-1];
        }

        //Set index 0 of this leg's array to whether this step met the target
        legLast20Steps[0] = targetMet;

        //If the trial name is exactly Error Feedback or Positive Feedback
        if(trial != null && (trial.getTrialName().equals("Error Feedback 1") ||
                trial.getTrialName().equals("Error Feedback 2") ||
                trial.getTrialName().equals("Error Feedback 3") ||
                trial.getTrialName().equals("Positive Feedback"))){

            //Check if THIS leg's target should be changed based on this new PTE
            checkIfTargetShouldChange(sampleNumber, isLeft);
        }

        //Return if feedback was given or not
        return feedbackGiven;

    }

    private void checkIfTargetShouldChange(int sampleNumber, boolean isLeft){

        //Only raise each leg's target once per trial
        if(isLeft ? leftHasTargetIncreased : rightHasTargetIncreased){
            return;
        }

        boolean[] legLast20Steps = isLeft ? leftLast20Steps : rightLast20Steps;

        int numberOfGoodSteps = 0;

        //Cycle through this leg's last 20 steps to count how many met the PTE target
        for(boolean step : legLast20Steps) {
            if(step) {
                numberOfGoodSteps++;
            }
        }

        if((double)numberOfGoodSteps/legLast20Steps.length >= 0.8){

            String legImuName;

            if(isLeft){
                //Change the left leg's target to its high target
                leftPeakThighAngleTarget = leftHighPeakThighAngleTarget;
                leftHasTargetIncreased = true;
                legImuName = LEFT_THIGH_IMU_NAME;
            }
            else{
                //Change the right leg's target to its high target
                rightPeakThighAngleTarget = rightHighPeakThighAngleTarget;
                rightHasTargetIncreased = true;
                legImuName = RIGHT_THIGH_IMU_NAME;
            }

            double newTarget = isLeft ? leftPeakThighAngleTarget : rightPeakThighAngleTarget;

            //Update the log with the change in target
            fileManager.writeToLogFile(legImuName + " Peak Thigh Angle Target Set To: " + newTarget + " At sample number: " + sampleNumber);

            //Update the UI with the change in this leg's target
            parkinsonThighExtensionStudyUI.updateGaitParameterOutput("TargetAngle", legImuName, String.format(Locale.US,"%.3f",newTarget));

        }

    }

    public void resetLast40StepsArray(){
        Arrays.fill(leftLast20Steps, false);
        Arrays.fill(rightLast20Steps, false);
        leftHasTargetIncreased = false;
        rightHasTargetIncreased = false;
    }

    public void resetTarget(){

        //Set each leg's target back to its own original (low) value
        leftPeakThighAngleTarget = leftLowPeakThighAngleTarget;
        rightPeakThighAngleTarget = rightLowPeakThighAngleTarget;

        //Update the log with the generated target values
        fileManager.writeToLogFile(LEFT_THIGH_IMU_NAME + " Peak Thigh Angle Target Set To: " + leftPeakThighAngleTarget + " At sample number: 0");
        fileManager.writeToLogFile(RIGHT_THIGH_IMU_NAME + " Peak Thigh Angle Target Set To: " + rightPeakThighAngleTarget + " At sample number: 0");

        //Update the UI with each leg's target
        parkinsonThighExtensionStudyUI.updateGaitParameterOutput("TargetAngle", LEFT_THIGH_IMU_NAME, String.format(Locale.US,"%.3f",leftPeakThighAngleTarget));
        parkinsonThighExtensionStudyUI.updateGaitParameterOutput("TargetAngle", RIGHT_THIGH_IMU_NAME, String.format(Locale.US,"%.3f",rightPeakThighAngleTarget));
    }

    public void generatePeakThighTarget(ParkinsonThighExtensionStudyTrial baselineTrial){

        double leftBaselineAverage = baselineTrial.getLeftPeakThighAngleAverage();
        double rightBaselineAverage = baselineTrial.getRightPeakThighAngleAverage();

        //Calculate each leg's target values from THAT leg's own baseline average
        leftLowPeakThighAngleTarget = 1.17 * leftBaselineAverage;
        leftHighPeakThighAngleTarget = 1.34 * leftBaselineAverage;
        rightLowPeakThighAngleTarget = 1.17 * rightBaselineAverage;
        rightHighPeakThighAngleTarget = 1.34 * rightBaselineAverage;

        //Set each leg's target to its own original (low) value
        leftPeakThighAngleTarget = leftLowPeakThighAngleTarget;
        rightPeakThighAngleTarget = rightLowPeakThighAngleTarget;

        //Update the log with the generated target values
        fileManager.writeToLogFile(LEFT_THIGH_IMU_NAME + " Peak Thigh Angle Target Set To: " + leftPeakThighAngleTarget + " At sample number: 0");
        fileManager.writeToLogFile(RIGHT_THIGH_IMU_NAME + " Peak Thigh Angle Target Set To: " + rightPeakThighAngleTarget + " At sample number: 0");

        //Update the UI with each leg's target
        parkinsonThighExtensionStudyUI.updateGaitParameterOutput("TargetAngle", LEFT_THIGH_IMU_NAME, String.format(Locale.US,"%.3f",leftPeakThighAngleTarget));
        parkinsonThighExtensionStudyUI.updateGaitParameterOutput("TargetAngle", RIGHT_THIGH_IMU_NAME, String.format(Locale.US,"%.3f",rightPeakThighAngleTarget));

    }

}
