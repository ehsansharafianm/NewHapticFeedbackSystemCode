package com.umainebiomechanicslab.gait_training_app.imus;

import android.content.Context;
import android.util.Log;

import com.umainebiomechanicslab.gait_training_app.FileManager;
import com.umainebiomechanicslab.gait_training_app.studymanagers.IMUManager;
import com.umainebiomechanicslab.gait_training_app.targetmanagers.ThighExtensionStudyAim2TargetManager;
import com.umainebiomechanicslab.gait_training_app.trials.Aim2ThighExtensionStudyTrial;
import com.umainebiomechanicslab.gait_training_app.trials.Trial;
import com.umainebiomechanicslab.gait_training_app.userinterfaces.Aim2ThighExtensionStudyUI;
import com.xsens.dot.android.sdk.events.DotData;

import java.util.Arrays;
import java.util.Locale;

public class StreamingIMUWithThighAlgorithmForAim2ThighExtensionStudy extends StreamingIMU{

    private Aim2ThighExtensionStudyTrial thighExtensionStudyTrial;
    private final Aim2ThighExtensionStudyUI thighExtensionStudyUI;
    private final ThighExtensionStudyAim2TargetManager targetManager;

    private final int MIN_SAMPLES_BETWEEN_PEAKS = 15;
    private final int MIN_EXTENSION_ANGLE = -4;
    private final int NUMBER_OF_CYCLES_UNTIL_STEADY_STATE = 10;
    private final int PACKET_COUNTER_STEP_OFFSET = 100000;
    private final int FEEDBACK_GIVEN_OFFSET = 100000000;

    private final double[] last5Angles;
    private double trialAngleSumForAverage;
    private double trialAngleSumAllSteps;
    private boolean trialAverageFinalized;
    private int lastPeakSample;
    private int stepCounter;
    private double mostRecentPeakThighAngle;
    private final Object sampleCounterLock = new Object();

    public StreamingIMUWithThighAlgorithmForAim2ThighExtensionStudy(String nameOfIMU, Context context, IMUManager imuManager,
                                                                    Aim2ThighExtensionStudyUI thighExtensionStudyUI,
                                                                    FileManager fileManager, int measurementMode,
                                                                    ThighExtensionStudyAim2TargetManager targetManager) {

        super(nameOfIMU, context, imuManager, thighExtensionStudyUI, fileManager, measurementMode);

        this.thighExtensionStudyUI = thighExtensionStudyUI;
        this.targetManager = targetManager;

        last5Angles = new double[5];

        trialAngleSumForAverage = 0;
        trialAngleSumAllSteps = 0;
        trialAverageFinalized = false;
        lastPeakSample = 0;
        stepCounter = 0;
        mostRecentPeakThighAngle = 0;

    }

    private void updateRecentAnglesArray(double newAngle, double[] recentAngles){

        //Advance all values of the recentAngles array one space (dropping the last one)
        for(int i = (recentAngles.length-1); i > 0; i--){
            recentAngles[i] = recentAngles[i-1];
        }

        //Set index 0 of recentAngles array to newAngle
        recentAngles[0] = newAngle;

    }

    private boolean isMinPeak(double [] recentAngles, double threshold){
        int potentialPeakIndex = recentAngles.length/2;

        /*
         * An angle cannot be considered a PTE unless falls below a certain threshold. This prevents
         * a PTE from being detected during slight movements when the subject is standing still. The
         * threshold we have used before is -4 degrees (4 degrees of backwards extension), but this
         * can be changed as necessary.
         * */
        if(recentAngles[potentialPeakIndex] > threshold){
            return false;
        }

        for(int i = 1; i <= potentialPeakIndex; i++){
            if(recentAngles[potentialPeakIndex] > recentAngles[potentialPeakIndex+i]){
                return false;
            }
            else if(recentAngles[potentialPeakIndex] > recentAngles[potentialPeakIndex-i]){
                return false;
            }
        }

        mostRecentPeakThighAngle = recentAngles[potentialPeakIndex];
        return true;

    }

    @Override
    public void startTrial(String trialName, String timeStamp, Trial trial, int trialDurationMin, boolean logData) {

        trialAngleSumForAverage = 0;
        trialAngleSumAllSteps = 0;
        trialAverageFinalized = false;
        lastPeakSample = 0;
        stepCounter = 0;

        mostRecentPeakThighAngle = 0;
        Arrays.fill(last5Angles, 0);

        this.thighExtensionStudyTrial = (Aim2ThighExtensionStudyTrial) trial;

        /*
         * After running the startTrial lines of code unique to a Streaming IMU with a data algorithm, run the
         * startTrial lines of code that all Streaming IMUs used (this is inherited from the parent StreamingIMU class
         * */
        super.startTrial(trialName, timeStamp, trial, trialDurationMin, logData);

    }

    /*
     * Compute and store this trial's average peak thigh-extension angle and step count on the
     * Trial object, write them to the log, and mark the IMU output "DONE". Called both when a
     * trial reaches its full duration and when it is stopped early (see stopTrial), so a trial
     * ended before its timer completes - e.g. a baseline the experimenter stops before 2 minutes
     * - still produces an average the target can be generated from. Idempotent: does nothing if
     * the average was already finalized or if this is a non-recording trial.
     */
    private void finalizeTrialAverage() {

        if (trialAverageFinalized) {
            return;
        }

        //Testing / Familiarization trials have no Trial object to record into.
        if (thighExtensionStudyTrial == null) {
            return;
        }

        double peakThighAngleAverage;
        int steadyStateSteps = stepCounter - NUMBER_OF_CYCLES_UNTIL_STEADY_STATE;

        if (steadyStateSteps > 0) {
            //Normal case: average only the steady-state strides (warm-up strides excluded).
            peakThighAngleAverage = trialAngleSumForAverage / steadyStateSteps;
        } else if (stepCounter > 0) {
            //Trial was stopped before the steady-state warm-up finished (e.g. a short baseline).
            //Fall back to averaging every detected stride so a target can still be computed.
            peakThighAngleAverage = trialAngleSumAllSteps / stepCounter;
        } else {
            //No strides were detected at all.
            peakThighAngleAverage = 0;
        }

        fileManager.writeToLogFile(String.format(Locale.US, "%s %s Angle Average: %.3f", nameOfIMU, trialName, peakThighAngleAverage));
        fileManager.writeToLogFile(nameOfIMU + " " + trialName + " Steps Taken: " + stepCounter);

        thighExtensionStudyTrial.updateCompletedTrialData(nameOfIMU, "PTE", peakThighAngleAverage);
        thighExtensionStudyTrial.updateCompletedTrialData(nameOfIMU, "PTECycleCount", stepCounter);

        thighExtensionStudyUI.updateIMUDataOutput(nameOfIMU, "DONE");

        trialAverageFinalized = true;
    }

    @Override
    public FileManager.DotLogFile stopTrial(boolean logData) {

        //Finalize the trial average now, so a trial stopped before its full duration (e.g. a
        //baseline ended early) still records an average and can produce a target. No-op if the
        //full-duration completion path already finalized it.
        synchronized (sampleCounterLock) {
            finalizeTrialAverage();
        }

        return super.stopTrial(logData);
    }

    @Override
    public void onDotDataChanged(String address, DotData dotData) {

        // ✅ ADD THIS LINE FIRST - before the existing log
        //Log.d("DATA_FLOW", nameOfIMU + " DATA packet received. trialName=" + trialName + ", sample=" + sampleCounter);


        if (isAwaitingHeadingResetAfterMeasurementStart) {
            isAwaitingHeadingResetAfterMeasurementStart = false; // Consume the flag so this only runs once.
            fileManager.writeToLogFile(nameOfIMU + " is now measuring. Sending resetHeading command.");
            movellaDotDevice.resetHeading();
            return; // Exit here. We don't want to process this first data packet.
        }
        else if (isAwaitingHeadingRevertAfterMeasurementStart) {
            isAwaitingHeadingRevertAfterMeasurementStart = false; // Consume the flag so this only runs once.
            fileManager.writeToLogFile(nameOfIMU + " is now measuring. Sending revertHeading command.");
            movellaDotDevice.revertHeading();
            return; // Exit here. We don't want to process this first data packet.
        }

        if(trialName == null){
            return;
        }

        double eulerAngleX = dotData.getEuler()[0];

        synchronized(sampleCounterLock) {

            //Diagnostic-only: capture the sensor's ground-truth clocks BEFORE the app
            //overwrites the packet counter below (Samsung desync investigation)
            logSyncDiagnostics(dotData);

            switch (trialName) {
                case "HeadingReset":
                case "HeadingRevert":
                    // Do nothing here. We are just waiting for the onDotHeadingChanged callback.
                    break;
            /*case "Initialization":
                if (sampleCounter < (outputFrequency * offsetInitializationDurationSec)){
                    if ((sampleCounter % outputFrequency) == 0) {
                        thighExtensionStudyUI.updateIMUDataOutput(nameOfIMU, "Initializing...");
                    }
                    trialAngleSum += eulerAngleX;
                } else if (sampleCounter == (outputFrequency * offsetInitializationDurationSec)){
                    offsetEulerAngle = trialAngleSum / (outputFrequency * offsetInitializationDurationSec);
                    thighExtensionStudyUI.updateIMUDataOutput(nameOfIMU, String.format(Locale.US,"Initialized %.3f",offsetEulerAngle));
                    fileManager.writeToLogFile(nameOfIMU + " Initialized Angle Offset: " + offsetEulerAngle);
                    offsetAnglesInitialized = true;
                    stopOffsetInitialization();
                }
                break;*/
                case "Initialization":
                    if (sampleCounter < (outputFrequency * offsetInitializationDurationSec)) {
                        if ((sampleCounter % outputFrequency) == 0) {
                            userInterface.updateIMUDataOutput(nameOfIMU, "Initializing...");
                            // ✅ ADD THIS
                            fileManager.writeToLogFile(nameOfIMU + " Initializing... sample " + sampleCounter + "/" + (outputFrequency * offsetInitializationDurationSec));
                        }
                        trialAngleSum += eulerAngleX;
                    } else if (sampleCounter == (outputFrequency * offsetInitializationDurationSec)) {
                        // ✅ ADD THIS
                        fileManager.writeToLogFile(nameOfIMU + " *** REACHED COMPLETION at sample " + sampleCounter + " ***");

                        offsetEulerAngle = trialAngleSum / (outputFrequency * offsetInitializationDurationSec);
                        offsetAnglesInitialized = true;

                        userInterface.updateIMUDataOutput(nameOfIMU, String.format(Locale.US, "Initialized %.3f", offsetEulerAngle));
                        fileManager.writeToLogFile(nameOfIMU + " Initialized Angle Offset: " + offsetEulerAngle);

                        stopOffsetInitializationWithoutManagerCall();
                    }
                    // ✅ ADD THIS - check if we somehow passed the target
                    else if (sampleCounter > (outputFrequency * offsetInitializationDurationSec)) {
                        if (sampleCounter % 60 == 0) {
                            fileManager.writeToLogFile(nameOfIMU + " WARNING: Passed target sample! Currently at " + sampleCounter);
                        }
                    }
                    break;

                case "Baseline Normal":
                case "Fast":
                case "Cooldown":
                case "Retention":

                    //Update the EulerX Value To The Offset Value
                    eulerAngleX = eulerAngleX - offsetEulerAngle;

                    //Set the packet counter to be the sample counter (may be changed in subsequent steps)
                    dotData.setPacketCounter(sampleCounter);

                    //Check to see that we haven't reached the end of the trial duration
                    if (sampleCounter <= (outputFrequency * 60 * trialDurationMin)) {

                        //Update the last3Angles array to include the most recently measured angle
                        updateRecentAnglesArray(eulerAngleX, last5Angles);

                        //Update the User Interface (time counter) if the sample falls on a whole number second
                        if ((sampleCounter % outputFrequency) == 0) {
                            //thighExtensionStudyUI.updateTextViewText(outputIMUTextViewID,((sampleCounter / outputFrequency / 60) + ":" + String.format(Locale.US, "%02d", ((sampleCounter / outputFrequency) % 60))));
                            thighExtensionStudyUI.updateIMUDataOutput(nameOfIMU, String.format(Locale.US, "%d:%02d", (sampleCounter / outputFrequency / 60), ((sampleCounter / outputFrequency) % 60)));
                        }

                        //Check to see if there was PTE in the most recent 3-sample window
                        if ((sampleCounter > 180) && (sampleCounter >= lastPeakSample + MIN_SAMPLES_BETWEEN_PEAKS) && isMinPeak(last5Angles, MIN_EXTENSION_ANGLE)) {

                            //The most recent Peak Sample is now the current sample
                            lastPeakSample = sampleCounter;

                            //Increase the number of steps taken by 1
                            stepCounter++;

                            //Update the packet counter to also show the number of steps taken
                            dotData.setPacketCounter((stepCounter * PACKET_COUNTER_STEP_OFFSET) + sampleCounter);

                            //Record every PTE for the per-stride CSV, from the first detected stride
                            thighExtensionStudyTrial.appendToGaitParameterArrayList(nameOfIMU, "PTE", mostRecentPeakThighAngle);

                            //Accumulate every stride so a trial stopped before steady state can
                            //still be averaged (fallback used by finalizeTrialAverage).
                            trialAngleSumAllSteps += mostRecentPeakThighAngle;

                            //Only steady-state strides count toward the trial average (unchanged, so
                            //the baseline-derived target is not affected)
                            if (stepCounter > NUMBER_OF_CYCLES_UNTIL_STEADY_STATE) {
                                trialAngleSumForAverage += mostRecentPeakThighAngle;
                            }

                            //Update the User Interface with the most recent PTE Angle
                            thighExtensionStudyUI.updateGaitParameterOutput("PTE", nameOfIMU, String.format(Locale.US, "%.3f", mostRecentPeakThighAngle));

                            //Update the User Interface to show the new number of steps taken
                            thighExtensionStudyUI.updateGaitParameterOutput("PTECycleCount", nameOfIMU, String.valueOf(stepCounter));
                        }

                        //Update the Data Log File with the Latest Data Packet
                        dotLogFile.getDotLogger().update(dotData);
                    }

                    //If we have reached the set trial duration, complete necessary UI and Trial Manager functions to complete trial
                    else if (sampleCounter == (outputFrequency * 60 * trialDurationMin) + 1) {

                        //Trial reached its full duration: finalize the average PTE and mark it
                        //complete. Early stops run the same path through stopTrial.
                        finalizeTrialAverage();
                    }
                    break;

                case "Error Feedback Familiarization":

                    //Update the EulerX Value To The Offset Value
                    eulerAngleX = eulerAngleX - offsetEulerAngle;

                    //Check to see that we haven't reached the end of the trial duration
                    if (sampleCounter <= (outputFrequency * 60 * trialDurationMin)) {

                        //Update the last3Angles array to include the most recently measured angle
                        updateRecentAnglesArray(eulerAngleX, last5Angles);

                        //Update the User Interface (time counter) if the sample falls on a whole number second
                        if ((sampleCounter % outputFrequency) == 0) {
                            thighExtensionStudyUI.updateIMUDataOutput(nameOfIMU, String.format(Locale.US, "%d:%02d", (sampleCounter / outputFrequency / 60), ((sampleCounter / outputFrequency) % 60)));
                        }

                        //Check to see if there was PTE in the most recent 3-sample window
                        if ((sampleCounter >= lastPeakSample + MIN_SAMPLES_BETWEEN_PEAKS) && isMinPeak(last5Angles, MIN_EXTENSION_ANGLE)) {

                            //The most recent Peak Sample is now the current sample
                            lastPeakSample = sampleCounter;

                            //Increase the number of steps taken by 1
                            stepCounter++;

                            //Send PTE to target manager to see if feedback should be given
                            targetManager.onPTEAngleDetected(mostRecentPeakThighAngle, nameOfIMU, sampleCounter, trialName, thighExtensionStudyTrial, true);

                            //Update the User Interface with the most recent PTE Angle
                            thighExtensionStudyUI.updateGaitParameterOutput("PTE", nameOfIMU, String.format(Locale.US, "%.3f", mostRecentPeakThighAngle));

                            //Update the User Interface to show the new number of steps taken
                            thighExtensionStudyUI.updateGaitParameterOutput("PTECycleCount", nameOfIMU, String.valueOf(stepCounter));
                        }

                    }

                    //If we have reached the set trial duration, complete necessary UI and Trial Manager functions to complete trial
                    else if (sampleCounter == (outputFrequency * 60 * trialDurationMin) + 1) {

                        //Update the User Interface to show that the trial is complete
                        thighExtensionStudyUI.updateIMUDataOutput(nameOfIMU, "DONE");
                    }
                    break;

                case "Error Feedback":
                case "Error Feedback 1":
                case "Error Feedback 2":
                case "Error Feedback 3":

                    //Update the EulerX Value To The Offset Value
                    eulerAngleX = eulerAngleX - offsetEulerAngle;

                    //Set the packet counter to be the sample counter (may be changed in subsequent steps)
                    dotData.setPacketCounter(sampleCounter);

                    //Check to see that we haven't reached the end of the trial duration
                    if (sampleCounter <= (outputFrequency * 60 * trialDurationMin)) {

                        //Update the last3Angles array to include the most recently measured angle
                        updateRecentAnglesArray(eulerAngleX, last5Angles);

                        //Update the User Interface (time counter) if the sample falls on a whole number second
                        if ((sampleCounter % outputFrequency) == 0) {
                            thighExtensionStudyUI.updateIMUDataOutput(nameOfIMU, String.format(Locale.US, "%d:%02d", (sampleCounter / outputFrequency / 60), ((sampleCounter / outputFrequency) % 60)));
                        }

                        //Check to see if there was PTE in the most recent 3-sample window
                        if ((sampleCounter > 180) && (sampleCounter >= lastPeakSample + MIN_SAMPLES_BETWEEN_PEAKS) && isMinPeak(last5Angles, MIN_EXTENSION_ANGLE)) {

                            //The most recent Peak Sample is now the current sample
                            lastPeakSample = sampleCounter;

                            //Increase the number of steps taken by 1
                            stepCounter++;

                            //Update the packet counter to also show the number of steps taken
                            dotData.setPacketCounter((stepCounter * PACKET_COUNTER_STEP_OFFSET) + sampleCounter);

                            //Record every PTE for the per-stride CSV, from the first detected stride
                            thighExtensionStudyTrial.appendToGaitParameterArrayList(nameOfIMU, "PTE", mostRecentPeakThighAngle);

                            //Accumulate every stride so a trial stopped before steady state can
                            //still be averaged (fallback used by finalizeTrialAverage).
                            trialAngleSumAllSteps += mostRecentPeakThighAngle;

                            //Only steady-state strides count toward the trial average (unchanged)
                            if (stepCounter > NUMBER_OF_CYCLES_UNTIL_STEADY_STATE) {
                                trialAngleSumForAverage += mostRecentPeakThighAngle;
                            }

                            //Send PTE to the target manager. The target value is recorded for every
                            //stride (to keep the CSV target column aligned with PTE), but feedback and
                            //target progression only happen after the steady-state warm-up - identical
                            //to the previous behavior.
                            boolean allowFeedback = (stepCounter > NUMBER_OF_CYCLES_UNTIL_STEADY_STATE);
                            boolean feedbackProvided = targetManager.onPTEAngleDetected(mostRecentPeakThighAngle, nameOfIMU,
                                    sampleCounter, trialName, thighExtensionStudyTrial, allowFeedback);

                            //If feedback was given, update the packet counter to show that feedback was given
                            if (feedbackProvided) {
                                dotData.setPacketCounter(FEEDBACK_GIVEN_OFFSET + (stepCounter * PACKET_COUNTER_STEP_OFFSET) + sampleCounter);
                            }

                            //Update the User Interface with the most recent PTE Angle
                            thighExtensionStudyUI.updateGaitParameterOutput("PTE", nameOfIMU, String.format(Locale.US, "%.3f", mostRecentPeakThighAngle));

                            //Update the User Interface to show the new number of steps taken
                            thighExtensionStudyUI.updateGaitParameterOutput("PTECycleCount", nameOfIMU, String.valueOf(stepCounter));
                        }

                        //Update the Data Log File with the Latest Data Packet
                        dotLogFile.getDotLogger().update(dotData);
                    }

                    //If we have reached the set trial duration, complete necessary UI and Trial Manager functions to complete trial
                    else if (sampleCounter == (outputFrequency * 60 * trialDurationMin) + 1) {

                        //Trial reached its full duration: finalize the average PTE and mark it
                        //complete. Early stops run the same path through stopTrial.
                        finalizeTrialAverage();
                    }
                    break;
            }

            //Increase the sample counter by 1
            sampleCounter++;
        }

    }

    private void stopOffsetInitializationWithoutManagerCall(){
        if(movellaDotDevice != null){
            try{
                if(movellaDotDevice.stopMeasuring()){
                    fileManager.writeToLogFile(nameOfIMU + " Measurement Stopped");
                }
                else{
                    fileManager.writeToLogFile("Error: " + nameOfIMU + " Not Connected");
                    userInterface.errorMessagePopUp("Error: " + nameOfIMU + " Not Connected");
                }
            } catch (NullPointerException e){
                fileManager.writeToLogFile("Error: " + nameOfIMU + " Not Connected");
                userInterface.errorMessagePopUp("Error: " + nameOfIMU + " Not Connected");
            }
        }

        // ✅ DON'T call manager here - let polling handle it
        // imuManager.onAngleOffsetInitializationComplete();
    }


}
