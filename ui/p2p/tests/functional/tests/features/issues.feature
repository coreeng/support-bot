@issues
Feature: Issues from Tickets
  As a member of a team that raises support tickets
  I want to see the issues those tickets were linked to
  So that I can tell whether a problem is already tracked, and who else it affects

  Scenario: A tenant finds the issues their team's tickets are linked to next to their tickets
    Given user "tenant@example.com" is member of "team-a"
    And the backend has issues linked to tickets
    When user "tenant@example.com" logs in
    Then user should NOT see "Issues" navigation button
    When user opens the "Issues from Tickets" tab on the home page
    Then the issues should be requested for the last week
    And the issues table should list "org/repo#1"
    And the issues table should not list "KEY-2"

  Scenario: Opening a ticket from an issue shows the issues it is linked to
    Given user "tenant@example.com" is member of "team-a"
    And the backend has issues linked to tickets
    When user "tenant@example.com" logs in
    And user opens the "Issues from Tickets" tab on the home page
    And user opens ticket "3" from the issues table
    Then ticket modal should open
    And the ticket should show the linked issue "org/repo#1"

  Scenario: A user with no team sees no issues and no team filters
    Given user has no teams
    And the backend has issues linked to tickets
    When user "notenant@example.com" logs in
    And user navigates directly to "/issues"
    Then the "Issues from Tickets" tab should be open
    And the open tab should say "No Team Access"
    And the issue filters should not be shown
